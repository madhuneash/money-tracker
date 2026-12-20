package app.moneytracker.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PICKED = DateTimeFormatter.ofPattern("dd/MM/yyyy (EEEE)", Locale.UK)

/** Adding a payment by hand, such as cash, with the calculator pad from the design. */
@Composable
fun AddScreen(categories: List<String>, accounts: List<String>, onClose: () -> Unit,
              parents: Map<String, String> = emptyMap(), onNewCategory: (String, String?) -> String? = { _, _ -> null },
              payees: List<String> = emptyList(),
              onSave: (LocalDate, String, String, Long, String, String) -> Unit) {
    var income by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(LocalDate.now()) }
    var expression by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var account by remember { mutableStateOf("Cash") }
    var payee by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val value = remember(expression) { Calculator.evaluate(expression) }
    val choices = if (income) listOf(Categories.INCOME) + categories.filter { it == Categories.TRANSFER }
        else categories.filter { it != Categories.INCOME }

    Column(Modifier.fillMaxSize().background(Palette.Background).systemBarsPadding()) {
        TopBar("Transaction", left = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } })
        Row(Modifier.fillMaxWidth().background(Palette.Surface)) {
            for ((label, isIncome) in listOf("Debit" to false, "Credit" to true)) {
                val bg by animateColorAsState(if (income == isIncome) Palette.CardHigh else Color.Transparent, label = "tab")
                Box(Modifier.weight(1f).background(bg).clickable { income = isIncome; category = "" }.padding(vertical = 13.dp), Alignment.Center) {
                    Text(label, color = if (income == isIncome) Palette.Text else Palette.Muted)
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Field("Select date") {
                Row(Modifier.clickable { picking = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(16.dp), tint = Palette.Muted)
                    Spacer(Modifier.width(6.dp)); Text(date.format(PICKED))
                }
            }
            Field(if (income) "Amount credited (${Money.symbol})" else "Amount debited (${Money.symbol})") {
                Text(expression.ifEmpty { "0" }, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                if (value != null && expression.any { it in "+-×" }) Text("= " + Money.format(value), color = Palette.AccentLight, style = MaterialTheme.typography.bodySmall)
            }
            Field("Category") {
                // Money in is income or a transfer; money out can go in any category, or a new one made here.
                if (income) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    for (c in choices) FilterChip(category == c, { category = c }, { Text(c, fontSize = 12.sp) },
                        leadingIcon = { Icon(categoryIcon(c), null, Modifier.size(16.dp)) })
                } else CategoryPicker(choices, parents, category, { category = it; error = "" }, onNewCategory)
            }
            Field("Account") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (a in (listOf("Cash") + accounts).distinct()) FilterChip(account == a, { account = a }, { Text(a, fontSize = 12.sp) })
                }
            }
            Field("Payee or shop") {
                // Shops already in your payments drop down as you type; a tap fills the box.
                Plain(payee, { payee = it.take(60) }, "e.g. Corner shop")
                Suggestions(payee, remember(payee, payees) { suggest(payee, payees) }) { payee = it }
            }
            Field("Notes") { Plain(note, { note = it.take(200) }, "Optional") }
            if (error.isNotEmpty()) Text(error, color = Palette.Red, modifier = Modifier.padding(vertical = 6.dp))
        }
        Keypad(
            onKey = { k -> error = ""; expression = Calculator.press(expression, k) },
            onReset = { expression = "" },
            onDone = {
                val pence = value
                when {
                    pence == null || pence <= 0 -> error = "Enter an amount above zero."
                    category.isEmpty() -> error = "Choose a category."
                    else -> onSave(date, account, payee.trim(), if (income) pence else -pence, category, note.trim())
                }
            })
    }
    if (picking) {
        val state = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        DatePickerDialog(onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    picking = false
                }) { Text("OK") }
            }) { DatePicker(state) }
    }
}

/**
 * Choosing a category: the main ones, then each one's subcategories under its name (Bills: Electricity,
 * Gas, Water...). Below, a new category can be made, on its own or under another, and is chosen at once.
 * [onCreate] makes it and gives back its name, or null if it could not.
 */
@Composable
fun CategoryPicker(categories: List<String>, parents: Map<String, String>, chosen: String, onPick: (String) -> Unit,
                   onCreate: (String, String?) -> String?) {
    val groups = remember(categories, parents) { Categories.grouped(categories, parents) }
    @Composable fun chip(c: String) = FilterChip(chosen == c, { onPick(c) }, { Text(c, fontSize = 12.sp) },
        leadingIcon = { Icon(categoryIcon(c), null, Modifier.size(16.dp)) })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
        for ((c, _) in groups) chip(c)
    }
    for ((parent, children) in groups) if (children.isNotEmpty()) {
        Text("$parent ›", color = Palette.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(start = 10.dp)) {
            for (c in children) chip(c)
        }
    }
    var newName by remember { mutableStateOf("") }
    var under by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    // Subcategories go one level deep under a spending category, as on the laptop.
    val tops = groups.map { it.first }.filter { it !in Categories.NOT_SPENDING && it != Categories.OTHER }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        InputField(newName, { newName = it.take(40) }, singleLine = true, label = { Text("New category") },
            modifier = Modifier.weight(1f).testTag("new category"))
        Spacer(Modifier.width(8.dp))
        FilledTonalButton(onClick = { onCreate(newName.trim(), under)?.let { onPick(it); newName = "" } },
            enabled = newName.trim().length >= 2) { Text("Add") }
    }
    Box {
        TextButton(onClick = { menu = true }) {
            Text(if (under == null) "On its own" else "Under $under", style = MaterialTheme.typography.bodySmall)
            Icon(Icons.Rounded.ArrowDropDown, null)
        }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("On its own") }, { under = null; menu = false })
            for (t in tops) DropdownMenuItem({ Text("Under $t") }, { under = t; menu = false },
                leadingIcon = { Icon(categoryIcon(t), null, Modifier.size(18.dp)) })
        }
    }
}

@Composable
private fun Field(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(label, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        content()
        HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun Plain(value: String, onChange: (String) -> Unit, hint: String) {
    TextField(value, onChange, placeholder = { Text(hint, color = Palette.Muted) }, singleLine = true,
        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun Keypad(onKey: (String) -> Unit, onReset: () -> Unit, onDone: () -> Unit) {
    val rows = listOf(listOf("+", "-", "×"), listOf("7", "8", "9"), listOf("4", "5", "6"), listOf("1", "2", "3"), listOf(".", "0", "⌫"))
    Column(Modifier.background(Palette.Surface).padding(6.dp)) {
        for (row in rows) Row {
            for (k in row) Box(Modifier.weight(1f).height(50.dp).padding(2.dp).clip(RoundedCornerShape(10.dp)).clickable { onKey(k) }, Alignment.Center) {
                Text(k, fontSize = if (k in "+-×") 18.sp else 20.sp, color = if (k in "+-×⌫") Palette.AccentLight else Palette.Text)
            }
        }
        Row(Modifier.padding(top = 4.dp)) {
            Button(onClick = onReset, colors = ButtonDefaults.buttonColors(containerColor = Palette.Red.copy(alpha = 0.8f)),
                shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f).height(50.dp).padding(2.dp)) { Text("Reset") }
            Button(onClick = onDone, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(2f).height(50.dp).padding(2.dp)) { Text("Save") }
        }
    }
}

/** The keypad's sums: + - × on amounts in pounds, worked out in pence. */
object Calculator {
    fun press(expr: String, key: String): String = when {
        key == "⌫" -> expr.dropLast(1)
        key in "+-×" -> if (expr.isEmpty() || expr.last() in "+-×.") expr else expr + key
        key == "." -> if (expr.takeLastWhile { it !in "+-×" }.contains('.')) expr else expr + key
        else -> {
            val part = expr.takeLastWhile { it !in "+-×" }
            if (part.substringAfter('.', "").length >= 2 && part.contains('.')) expr else if (expr.length >= 24) expr else expr + key
        }
    }

    fun evaluate(expr: String): Long? {
        if (expr.isEmpty()) return null
        val tokens = Regex("[+\\-×]|[\\d.]+").findAll(expr).map { it.value }.toList()
        return runCatching {
            // × first, then + and -.
            val terms = mutableListOf<Pair<String, java.math.BigDecimal>>()
            var sign = "+"
            var i = 0
            while (i < tokens.size) {
                var value = java.math.BigDecimal(tokens[i]); i++
                while (i + 1 < tokens.size && tokens[i] == "×") { value = value.multiply(java.math.BigDecimal(tokens[i + 1])); i += 2 }
                terms.add(sign to value)
                if (i < tokens.size) { sign = tokens[i]; i++ }
            }
            val total = terms.fold(java.math.BigDecimal.ZERO) { acc, (s, v) -> if (s == "+") acc + v else acc - v }
            total.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact()
        }.getOrNull()
    }
}

/** Opened by tapping a payment: change its category, add a note, or delete one you typed in. */
@Composable
fun EntrySheet(entry: Entry, categories: List<String>, onDismiss: () -> Unit,
               onCategory: (String, Boolean) -> Unit, onNote: (String) -> Unit, onDelete: () -> Unit,
               items: List<app.moneytracker.core.BillItem> = emptyList(), onRemoveItems: () -> Unit = {},
               onSaveItems: (List<app.moneytracker.core.BillItem>) -> Unit = {},
               parents: Map<String, String> = emptyMap(), onNewCategory: (String, String?) -> String? = { n, _ -> n }) {
    var similar by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf(entry.note) }
    TypingSheet(onDismiss = { if (note != entry.note) onNote(note); onDismiss() }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CategoryBadge(entry.category)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.description, fontWeight = FontWeight.SemiBold)
                    Text("${entry.date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK))} · ${entry.account}" +
                        (if (entry.manual) " · set by you" else "") + (if (entry.matched) " · transfer between your accounts" else ""),
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(Money.format(entry.pence, true), color = amountColour(entry), fontWeight = FontWeight.Bold)
            }
            ItemsList(items, onRemoveItems, onSaveItems, paid = -entry.pence)
            Spacer(Modifier.height(18.dp))
            Text("Category", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(6.dp))
            CategoryPicker(categories, parents, entry.category, { c -> if (c != entry.category) onCategory(c, similar) }, onNewCategory)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { similar = !similar }.padding(vertical = 8.dp)) {
                Switch(similar, { similar = it })
                Spacer(Modifier.width(10.dp))
                Text("Also move similar payments, now and in later imports", style = MaterialTheme.typography.bodySmall)
            }
            InputField(note, { note = it.take(200) }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
            if (entry.typedIn) TextButton(onClick = onDelete, modifier = Modifier.padding(top = 8.dp)) {
                Icon(Icons.Rounded.Delete, null, tint = Palette.Red); Spacer(Modifier.width(6.dp)); Text("Delete this payment", color = Palette.Red)
            }
        }
    }
}
