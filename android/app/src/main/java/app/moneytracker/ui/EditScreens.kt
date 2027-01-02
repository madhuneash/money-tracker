package app.moneytracker.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.ui.draw.scale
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PICKED = DateTimeFormatter.ofPattern("dd/MM/yyyy (EEEE)", Locale.UK)

/** This form lies over a page that is still there: a touch between its keys must not scroll or press what is behind it. */
private fun Modifier.keepTouches() = pointerInput(Unit) {}

/** Adding a payment by hand, such as cash, with the calculator pad from the design. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddScreen(categories: List<String>, accounts: List<String>, onClose: () -> Unit,
              parents: Map<String, String> = emptyMap(), onNewCategory: (String, String?) -> String? = { _, _ -> null },
              payees: List<String> = emptyList(),
              usual: Map<String, String> = emptyMap(),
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

    val haptic = rememberHaptic()
    val notesFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // A recent payee fills the box and, when there is one, the category it usually goes in.
    fun pickPayee(name: String) {
        haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
        payee = name
        usual[name]?.takeIf { it in choices }?.let { category = it; error = "" }
    }
    // On a phone held sideways the keypad stands beside the form.
    val short = isShort()
    val cramped = isCramped()
    val form: @Composable ColumnScope.() -> Unit = {
        if (!short && !cramped) Box(Modifier.fillMaxWidth(), Alignment.Center) { androidx.compose.material3.BottomSheetDefaults.DragHandle(color = Palette.Muted) }
        TopBar("Transaction", left = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } })
        // Money out or money in, as a two-way switch.
        Segments(listOf(false, true), income, listOf({ if (it) "Credit" else "Debit" }),
            { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick); income = it; category = "" }, Modifier.padding(horizontal = 16.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val dateField: @Composable () -> Unit = { Field("Select date") {
                Row(Modifier.clickable { picking = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CalendarMonth, null, Modifier.size(16.dp), tint = Palette.Muted)
                    Spacer(Modifier.width(6.dp)); FitText(date.format(PICKED), date.format(PICKED).substringBefore(" ("), align = Alignment.CenterStart)
                }
            } }
            // On a small screen the amount goes first, or the keypad would hide what it types.
            if (!cramped) dateField()
            Field(if (income) "Amount credited (${Money.symbol})" else "Amount debited (${Money.symbol})") {
                FitText(Money.symbol + expression.ifEmpty { "0" }, style = MaterialTheme.typography.displaySmall, align = Alignment.CenterStart)
                if (value != null && expression.any { it in "+-×÷" }) Text("= " + Money.format(value), color = Palette.Platinum, style = MaterialTheme.typography.titleMedium)
            }
            if (cramped) dateField()
            Field("Category") {
                // Money in is income or a transfer; money out can go in any category, or a new one made here.
                if (income) ChipFlow(Modifier.padding(top = 2.dp)) {
                    for (c in choices) FilterChip(category == c, { category = c }, { ChipText(c) },
                        leadingIcon = { Icon(categoryIcon(c), null, Modifier.size(16.dp)) })
                } else CategoryPicker(choices, parents, category, { category = it; error = "" }, onNewCategory)
            }
            Field("Account") {
                ChipFlow(Modifier.padding(top = 2.dp)) {
                    for (a in (listOf("Cash") + accounts).distinct()) FilterChip(account == a, { account = a }, { ChipText(a) })
                }
            }
            Field("Payee or shop") {
                // Recent payees, one tap each.
                // They stay while typing: without them the box would jump up at the first letter.
                if (payees.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in payees.take(6)) Text(p, maxLines = 1, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.silverCard(Palette.CardHigh, Palette.Edge, RoundedCornerShape(50)).clickable { pickPayee(p) }
                            .padding(horizontal = 12.dp, vertical = 7.dp))
                }
                // Shops already in your payments drop down as you type; a tap fills the box. "450 Dinner" or
                // "Dinner 4.50" also fills the amount, when none is typed yet.
                Plain(payee, { typed ->
                    val q = app.moneytracker.core.Quick.parse(typed)
                    if (q.pence != null && q.payee.isNotEmpty() && expression.isEmpty()) {
                        expression = java.math.BigDecimal.valueOf(q.pence, 2).stripTrailingZeros().toPlainString(); payee = q.payee.take(60)
                    } else payee = typed.take(60)
                }, "e.g. Corner shop, or 450 Dinner", next = { notesFocus.requestFocus() })
                Suggestions(payee, remember(payee, payees) { suggest(payee, payees) }) { pickPayee(it) }
            }
            Field("Notes") { Plain(note, { note = it.take(200) }, "Optional", modifier = Modifier.focusRequester(notesFocus)) }
        }
        // Under the form, not in it, so it is seen however far the form is scrolled.
        if (error.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.ErrorOutline, null, Modifier.size(18.dp), tint = Palette.Red)
            Spacer(Modifier.width(8.dp))
            Text(error, color = Palette.Red, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val keys: @Composable (Modifier) -> Unit = { place ->
        Keypad(place,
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
    // While the phone's keyboard is open the form takes the room above it, and the keypad waits.
    if (short) Row(Modifier.fillMaxSize().keepTouches().background(Palette.Deep).systemBarsPadding().imePadding(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).fillMaxHeight()) { form() }
        if (!WindowInsets.isImeVisible) keys(Modifier.weight(0.8f))
    } else Column(Modifier.fillMaxSize().keepTouches().background(Palette.Deep).systemBarsPadding().imePadding()) {
        form()
        if (!WindowInsets.isImeVisible) keys(Modifier)
    }
    if (picking) DateDialog(date, onDismiss = { picking = false }, past = false) { date = it; picking = false }
}

/** The calendar to choose a day from; with [past], none after today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DateDialog(date: LocalDate, onDismiss: () -> Unit, past: Boolean = true, onPick: (LocalDate) -> Unit) {
    KeyboardAway()
    fun millis(d: LocalDate) = d.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
    val state = rememberDatePickerState(initialSelectedDateMillis = millis(date), selectableDates = remember {
        if (!past) DatePickerDefaults.AllDates else object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= millis(LocalDate.now())
            override fun isSelectableYear(year: Int) = year in 2015..LocalDate.now().year
        }
    })
    // Not DatePickerDialog: it is always 360 wide, so its sides are cut off on a smaller phone. This one is drawn smaller there.
    BasicAlertDialog(onDismiss, Modifier.padding(horizontal = 8.dp, vertical = 16.dp), androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 360.dp), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column {
                BoxWithConstraints(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    val here = androidx.compose.ui.platform.LocalDensity.current
                    val fit = (maxWidth / 360.dp).coerceAtMost(1f)
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(here.density * fit, here.fontScale)) {
                        val colors = DatePickerDefaults.colors(containerColor = Color.Transparent)
                        // On a phone held sideways the heading would leave no room for the days.
                        if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480)
                            DatePicker(state, colors = colors, title = null, headline = null, showModeToggle = false)
                        else DatePicker(state, colors = colors)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(onClick = { state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss() }) { Text("OK") }
                }
            }
        }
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
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    @Composable fun chip(c: String) = FilterChip(chosen == c, { focus.clearFocus(); onPick(c) }, { ChipText(c) },
        leadingIcon = { Icon(categoryIcon(c), null, Modifier.size(16.dp)) })
    ChipFlow(Modifier.padding(top = 2.dp)) {
        for ((c, _) in groups) chip(c)
    }
    for ((parent, children) in groups) if (children.isNotEmpty()) {
        Text("Kinds of $parent", color = Palette.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
        ChipFlow {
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
        FilledTonalButton(onClick = { onCreate(newName.trim(), under)?.let { focus.clearFocus(); onPick(it); newName = "" } },
            enabled = newName.trim().length >= 2) { Text("Add") }
    }
    Box {
        TextLink(if (under == null) "On its own" else "Under $under", onClick = { menu = true }, trailing = Icons.Rounded.ArrowDropDown)
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text("On its own") }, { under = null; menu = false })
            for (t in tops) DropdownMenuItem({ Text("Under $t") }, { under = t; menu = false },
                leadingIcon = { Icon(categoryIcon(t), null, Modifier.size(18.dp)) })
        }
    }
}

@Composable
private fun Field(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Text(label, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        content()
        HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun Plain(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, next: (() -> Unit)? = null) {
    TextField(value, onChange, placeholder = { Text(hint, color = Palette.Muted) }, singleLine = true,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = if (next != null) androidx.compose.ui.text.input.ImeAction.Next else androidx.compose.ui.text.input.ImeAction.Done),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onNext = { next?.invoke() }),
        trailingIcon = {
            androidx.compose.animation.AnimatedVisibility(value.isNotEmpty(), enter = androidx.compose.animation.scaleIn() + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.scaleOut() + androidx.compose.animation.fadeOut()) {
                IconButton({ onChange("") }) { Icon(Icons.Rounded.Close, "Clear", tint = Palette.Muted) }
            }
        },
        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        // The box has a margin of its own inside; widened by that much, its text starts under the label.
        modifier = modifier.fillMaxWidth().layout { box, limits ->
            val margin = 16.dp.roundToPx()
            val wide = limits.maxWidth + 2 * margin
            val placed = box.measure(limits.copy(minWidth = wide, maxWidth = wide))
            layout(limits.maxWidth, placed.height) { placed.place(-margin, 0) }
        })
}

@Composable
private fun Keypad(modifier: Modifier, onKey: (String) -> Unit, onReset: () -> Unit, onDone: () -> Unit) {
    val rows = listOf(listOf("7", "8", "9", "÷"), listOf("4", "5", "6", "×"), listOf("1", "2", "3", "-"), listOf(".", "0", "⌫", "+"))
    val haptic = rememberHaptic()
    // Shorter keys on a short screen, so the form above keeps some room.
    val tall = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val key = if (isShort()) ((tall - 130) / 4).coerceIn(36, 52).dp else if (isCramped()) 42.dp else 52.dp
    Column(modifier.background(Palette.Deep).padding(horizontal = 13.dp, vertical = 6.dp)) {
        for (row in rows) Row {
            for (k in row) {
                val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val pressed by source.collectIsPressedAsState()
                val squeeze by animateFloatAsState(if (pressed) 0.92f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh), label = "key")
                val op = k in listOf("+", "-", "×", "÷", "⌫")
                Box(Modifier.weight(1f).height(key).padding(3.dp).scale(squeeze)
                    .silverCard(if (pressed) Palette.Card else Palette.CardHigh, if (pressed) Palette.EdgeBright else Palette.Edge, RoundedCornerShape(14.dp))
                    .clickable(source, indication = null) { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove); onKey(k) },
                    Alignment.Center) {
                    if (k == "⌫") Icon(Icons.AutoMirrored.Rounded.Backspace, "Delete", tint = Palette.Platinum)
                    else Text(k, fontSize = if (op) 20.sp else 22.sp, fontWeight = FontWeight.Medium, color = if (op) Palette.Platinum else Palette.Text)
                }
            }
        }
        Row(Modifier.padding(start = 3.dp, end = 3.dp, top = 6.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PopButton(onClick = onReset, danger = true, modifier = Modifier.weight(1f)) { ButtonText("Reset") }
            PopButton(onClick = onDone, modifier = Modifier.weight(2f)) { ButtonText("Save") }
        }
    }
}

/** The keypad's sums: + - × ÷ on amounts in pounds, worked out in pence. */
object Calculator {
    private const val OPS = "+-×÷"
    fun press(expr: String, key: String): String = when {
        key == "⌫" -> expr.dropLast(1)
        key in OPS -> if (expr.isEmpty() || expr.last() in "$OPS.") expr else expr + key
        key == "." -> if (expr.takeLastWhile { it !in OPS }.contains('.')) expr else expr + key
        else -> {
            val part = expr.takeLastWhile { it !in OPS }
            if (part.substringAfter('.', "").length >= 2 && part.contains('.')) expr else if (expr.length >= 24) expr else expr + key
        }
    }

    fun evaluate(expr: String): Long? {
        if (expr.isEmpty()) return null
        val tokens = Regex("[+\\-×÷]|[\\d.]+").findAll(expr).map { it.value }.toList()
        return runCatching {
            // × and ÷ first, then + and -.
            val terms = mutableListOf<Pair<String, java.math.BigDecimal>>()
            var sign = "+"
            var i = 0
            while (i < tokens.size) {
                var value = java.math.BigDecimal(tokens[i]); i++
                while (i + 1 < tokens.size && (tokens[i] == "×" || tokens[i] == "÷")) {
                    val by = java.math.BigDecimal(tokens[i + 1])
                    value = if (tokens[i] == "×") value.multiply(by) else value.divide(by, 4, java.math.RoundingMode.HALF_UP)
                    i += 2
                }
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
               parents: Map<String, String> = emptyMap(), onNewCategory: (String, String?) -> String? = { n, _ -> n },
               onGift: (Boolean) -> Unit = {}, giftValue: Long? = null, onGiftValue: (Long) -> Unit = {},
               onDate: (LocalDate) -> Unit = {}, onShop: (String) -> Unit = {}, onPaidByGift: (Boolean) -> Unit = {},
               trips: List<app.moneytracker.core.TripView> = emptyList(), onTrip: (String, String) -> Unit = { _, _ -> },
               refundOptions: () -> List<Entry> = { emptyList() }, onRefund: (String, String?) -> Unit = { _, _ -> }) {
    val waiting = entry.account == app.moneytracker.data.Repository.AWAITING
    var dating by remember { mutableStateOf(false) }
    if (dating) DateDialog(entry.ordered.firstOrNull()?.takeIf { !entry.ownDate } ?: entry.date, onDismiss = { dating = false }) { dating = false; onDate(it) }
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        var shop by remember { mutableStateOf(entry.description) }
        FormSheet(onDismissRequest = { naming = false }, title = { Text("Change shop") },
            text = {
                Column {
                    InputField(shop, { shop = it.take(60) }, label = { Text("Shop name") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words))
                    if (waiting) Text("The bank's payment is matched by this name when its statement is imported.", color = Palette.Muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { PopButton(onClick = { naming = false; onShop(shop) }, enabled = shop.isNotBlank() && shop.trim() != entry.description) { ButtonText("Save shop", "Save") } },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
    }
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
                Spacer(Modifier.width(12.dp))
                Text(Money.format(entry.pence, true), color = amountColour(entry), fontWeight = FontWeight.Bold, maxLines = 1)
            }
            if (entry.ordered.isNotEmpty())
                Text(app.moneytracker.core.Orders.long(entry.ordered) + ". Listed on the day the bank took the money.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            entry.gift?.let { g ->
                Text("${Money.format(g.value)} by gift card" +
                    (if (g.cost < g.value) " (cost you ${Money.format(g.cost)})" else "") + " + ${Money.format(-entry.paid)} " +
                    when { waiting -> "awaiting its statement"; entry.account == app.moneytracker.core.GiftCards.ACCOUNT -> "by another gift card"; else -> "by ${entry.account}" },
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
            if (entry.ownDate || items.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (entry.ownDate) TextLink("Change shop", { naming = true }, icon = Icons.Rounded.Edit)
                TextLink(if (entry.ownDate) "Change date" else "Change order date", { dating = true }, icon = Icons.Rounded.CalendarMonth)
            }
            // What the bill calls a card may be a gift card, such as a one4all Visa.
            val byGift = entry.account == app.moneytracker.core.GiftCards.ACCOUNT
            if (entry.pence < 0 && (waiting || byGift || entry.account == "Cash" && items.isNotEmpty()))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp).clickable { onPaidByGift(!byGift) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (entry.gift == null) "Paid by gift card" else "The ${Money.format(-entry.paid)} was a gift card too",
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Even if the bill says Visa, as for a one4all card", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(byGift, { onPaidByGift(it) }, Modifier.testTag("paid by gift switch"))
                }
            ItemsList(items, onRemoveItems, onSaveItems, paid = -entry.pence)
            // Only this payment: others to the same person or shop stay as they are.
            if (entry.pence < 0 && entry.gift == null && !byGift && !(waiting && items.isNotEmpty() && entry.category != Categories.GIFT_CARDS)) {
                val gift = entry.category == Categories.GIFT_CARDS
                Row(Modifier.fillMaxWidth().padding(top = 14.dp).clickable { onGift(!gift) }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("This is a gift card", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Only this payment, not others to the same payee", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(gift, { onGift(it) }, Modifier.testTag("gift switch"))
                }
                if (gift) {
                    var worth by remember(giftValue) { mutableStateOf(giftValue?.let { app.moneytracker.core.Money.plain(it) }.orEmpty()) }
                    val face = runCatching { app.moneytracker.core.Money.pence(worth) }.getOrDefault(0)
                    CardValueField(-entry.pence, worth) { worth = it }
                    if (face > 0 && face != giftValue) TextLink("Save value", { onGiftValue(face) })
                }
            }
            if (entry.category == Categories.INCOME || entry.category !in Categories.NOT_SPENDING) RefundRows(entry, refundOptions, onRefund)
            if (trips.isNotEmpty() && entry.category !in Categories.NOT_SPENDING) TripChoiceRows(entry, trips, onTrip)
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
            if (entry.typedIn) TextLink("Delete this payment", onDelete, Modifier.padding(top = 8.dp), color = Palette.Red, icon = Icons.Rounded.Delete)
        }
    }
}

/** What was given back of this payment, or what this money gave back, with a way to say so or that it was not. */
@Composable
private fun RefundRows(entry: Entry, options: () -> List<Entry>, onRefund: (String, String?) -> Unit) {
    val day = remember { DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK) }
    var choosing by remember(entry) { mutableStateOf(false) }
    val out = entry.pence < 0
    entry.refund?.let { r ->
        for (o in r.others) Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(if (out) "${Money.format(o.pence)} refunded" else "Refund of ${Money.format(o.pence)}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("${o.date.format(day)} · ${o.description}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(12.dp))
            TextLink("Not a refund", { if (out) onRefund(o.id, null) else onRefund(entry.id, null) })
        }
        Text(when {
            entry.counted == 0L -> "Neither payment counts in your spending or income."
            out -> "Only the ${Money.format(-entry.counted)} you did not get back counts as spending."
            else -> "The other ${Money.format(entry.counted)} still counts."
        }, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
    if (entry.pence != 0L && entry.counted != 0L && (out || entry.refund == null))
        TextLink(if (out) "This was refunded" else "This is a refund", { choosing = true }, Modifier.padding(top = 6.dp))
    if (choosing) {
        val fit = remember { options() }
        val shop = remember { app.moneytracker.core.Refunds.key(entry.description) }
        // Chosen for you only when it is the same shop and amount.
        var chosen by remember { mutableStateOf(fit.firstOrNull()?.takeIf { it.pence == -entry.pence && app.moneytracker.core.Refunds.key(it.description) == shop }?.id) }
        FormSheet(onDismissRequest = { choosing = false },
            title = { Text(if (out) "Which money came back?" else "What did it give back?") },
            text = {
                Column {
                    Text("${entry.description} · ${entry.date.format(day)} · ${Money.format(entry.pence, sign = true)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Text(when {
                        fit.isEmpty() && out -> "No money came in within a year after it. If it did, import that statement first."
                        fit.isEmpty() -> "No payment made in the year before it is left to choose."
                        else -> "What came back is taken off the payment, and does not count as income."
                    }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                    for (p in fit) Row(Modifier.fillMaxWidth().clickable { chosen = p.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen == p.id, onClick = { chosen = p.id })
                        Column(Modifier.weight(1f)) {
                            Text(p.description, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text("${p.date.format(day)} · ${p.account}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(Money.format(p.pence, sign = true), maxLines = 1)
                    }
                }
            },
            confirmButton = { if (fit.isNotEmpty()) PopButton(enabled = chosen != null, onClick = {
                choosing = false
                chosen?.let { if (out) onRefund(it, entry.id) else onRefund(entry.id, it) }
            }) { ButtonText(if (out) "Mark as refunded" else "Mark as a refund", if (out) "Refunded" else "Refund") } },
            dismissButton = { TextButton(onClick = { choosing = false }) { Text(if (fit.isEmpty()) "Close" else "Cancel") } })
    }
}
