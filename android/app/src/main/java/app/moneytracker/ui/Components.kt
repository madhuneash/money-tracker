package app.moneytracker.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.Entry
import app.moneytracker.core.Mode
import app.moneytracker.core.Money
import app.moneytracker.core.Period
import app.moneytracker.core.Totals
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("EEEE", Locale.UK)
private val DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK)

/** A figure on its way from one amount to another. Only the share of the way is a Float: one cannot hold every penny above 167,772.16. */
internal fun moneyBetween(from: Long, to: Long, part: Float): Long = if (part >= 1f) to else from + ((to - from) * part.toDouble()).toLong()

/** Counts up or down to a new figure, so changes are easy to follow. */
@Composable
fun AnimatedMoney(pence: Long, color: Color, size: Float = 16f, sign: Boolean = false, modifier: Modifier = Modifier) {
    var shown by remember { mutableLongStateOf(pence) }
    LaunchedEffect(pence) {
        val from = shown
        if (from != pence) animate(0f, 1f, animationSpec = tween(550, easing = FastOutSlowInEasing)) { part, _ -> shown = moneyBetween(from, pence, part) }
        shown = pence
    }
    Text(Money.format(shown, sign), color = color, fontSize = size.sp, lineHeight = (size * 1.3f).sp, fontWeight = FontWeight.Bold,
        maxLines = 1, softWrap = false, modifier = modifier)
}

@Composable
fun TopBar(title: String, left: (@Composable () -> Unit)? = null, right: (@Composable RowScope.() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp)) {
        Box(Modifier.align(Alignment.CenterStart)) { left?.invoke() }
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.Center))
        Row(Modifier.align(Alignment.CenterEnd)) { right?.invoke(this) }
    }
}

/** "Tuesday / 24 Dec 2026" with arrows; swipe sideways on the list does the same. */
@Composable
fun PeriodHeader(period: Period, onStep: (Long) -> Unit, canGoBack: Boolean = true, canGoOn: Boolean = true) {
    val (small, big) = when (period.mode) {
        Mode.DAY -> period.anchor.format(DAY) to period.anchor.format(DATE)
        Mode.WEEK -> "Week" to "${period.from.format(SHORT)} – ${period.to.format(SHORT)}"
        Mode.MONTH, Mode.CALENDAR -> "Month" to period.anchor.format(MONTH)
        Mode.YEAR -> "Jan – Dec" to period.anchor.year.toString()
    }
    // The arrows stay at the page's margins, however long the date between them is.
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onStep(-1) }, enabled = canGoBack) { Icon(Icons.Rounded.ChevronLeft, "Earlier", tint = if (canGoBack) Palette.AccentLight else Palette.Edge) }
        AnimatedContent(small to big, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) }, label = "period",
            modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { (s, b) ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(s, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                FitText(b, style = MaterialTheme.typography.headlineSmall)
            }
        }
        IconButton(onClick = { onStep(1) }, enabled = canGoOn) { Icon(Icons.Rounded.ChevronRight, "Later", tint = if (canGoOn) Palette.AccentLight else Palette.Edge) }
    }
}

@Composable
fun <T> Pills(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier, short: ((T) -> String)? = null) {
    val style = MaterialTheme.typography.bodyMedium
    val words = listOfNotNull(options.map(label), short?.let { options.map(it) })
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
    val fit = rememberEqualFit(words, style, maxWidth, 12.dp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (o in options) {
            val chosen = o == selected
            val bg by animateColorAsState(if (chosen) Palette.CardHigh else Color.Transparent, label = "pill")
            val shown = words[fit.form][options.indexOf(o)]
            Text(shown, color = if (chosen) MaterialTheme.colorScheme.onSecondaryContainer else Palette.Muted, style = style.scaled(fit.scale),
                maxLines = 1, softWrap = false, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(50)).background(bg).clickable(role = androidx.compose.ui.semantics.Role.Tab) { onSelect(o) }
                    .spoken(shown, label(o)).padding(vertical = 8.dp))
        }
    }
    }
}

/**
 * Credits (money in) and debits (money out) in the period, and the balance in the accounts at its end. Savings are
 * neither, so they have a line of their own: what moved in the period, and what is [held] there (null: never used).
 */
@Composable
fun SummaryStrip(t: Totals, balance: Long, held: Long? = null) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
        // The three amounts, and the three names, are each one size: the size at which the longest fits.
        val amounts = listOf(t.income, -t.outcome, balance).map { Money.format(it) }
        val money = rememberEqualFit(listOf(amounts), MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), maxWidth, 12.dp).scale
        val names = rememberEqualFit(listOf(listOf("CREDITS", "DEBITS", "BALANCE")), MaterialTheme.typography.labelSmall, maxWidth, 12.dp).scale
        Column(Modifier.fillMaxWidth().moneyCard()) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Cell("CREDITS", t.income, Palette.Green, money, names, Modifier.weight(1f))
            Cell("DEBITS", -t.outcome, Palette.Red, money, names, Modifier.weight(1f))
            Cell("BALANCE", balance, if (balance < 0) Palette.Red else Palette.Text, money, names,
                Modifier.weight(1f).fillMaxHeight().background(Palette.Platinum.copy(alpha = 0.08f)))
        }
        if (held != null) {
            HorizontalDivider(color = Palette.Line)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MicroHeader("Savings", color = Palette.Savings)
                Spacer(Modifier.width(12.dp))
                val total = Money.format(held)
                val moved = if (t.saved > 0) Money.format(t.saved) + " added · " else if (t.saved < 0) Money.format(-t.saved) + " taken out · " else ""
                Box(Modifier.weight(1f), Alignment.CenterEnd) {
                    FitText(moved + total + " held", total, color = Palette.Savings, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        }
    }
}

@Composable
private fun Cell(label: String, pence: Long, color: Color, money: Float, name: Float, modifier: Modifier) {
    Column(modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Palette.Muted, style = MaterialTheme.typography.labelSmall.scaled(name), maxLines = 1, softWrap = false)
        Spacer(Modifier.height(2.dp))
        AnimatedMoney(pence, color, 16f * money)
    }
}

@Composable
fun CategoryBadge(category: String, tint: Color = Palette.Text, onClick: (() -> Unit)? = null) {
    Box(Modifier.size(40.dp).silverCard(Palette.CardHigh, Palette.Edge, RoundedCornerShape(12.dp))
        .then(if (onClick != null) Modifier.clickable(onClickLabel = "Change category", onClick = onClick) else Modifier), Alignment.Center) {
        Icon(categoryIcon(category), if (onClick != null) "Change category of this payment" else null,
            tint = if (tint == Palette.Text) Palette.Platinum else tint, modifier = Modifier.size(20.dp))
    }
}

/** One transaction: who was paid, its category and account beneath, and the amount at the right edge. */
@Composable
fun EntryRow(e: Entry, hasItems: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) { EntryContent(e, hasItems) }
}

/** What a payment row shows, for [EntryRow] and for lists where payments can be picked. */
@Composable
fun RowScope.EntryContent(e: Entry, hasItems: Boolean = false, onBadge: (() -> Unit)? = null) {
        CategoryBadge(e.category, onClick = onBadge)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.note.ifBlank { e.description }.ifBlank { e.category }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (hasItems) Icon(Icons.AutoMirrored.Rounded.ReceiptLong, "Has items", tint = Palette.AccentLight, modifier = Modifier.padding(end = 4.dp).size(13.dp))
                Text(refundMark(e) + e.category + (if (e.ordered.isEmpty()) "" else " · " + app.moneytracker.core.Orders.short(e.ordered)) + " · " + e.paidWith, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(Money.format(e.pence, sign = true), color = amountColour(e), fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium, maxLines = 1)
}

/** Said first in a payment's small line, where it is never cut off. */
fun refundMark(e: Entry) = when {
    e.refund == null -> ""
    e.pence > 0 -> "Refund · "
    e.counted == 0L -> "Refunded · "
    else -> "${Money.format(e.refund.pence)} refunded · "
}

@Composable
fun amountColour(e: Entry) = when {
    app.moneytracker.core.Ledger.isSaving(e) -> Palette.Savings
    e.matched || e.category == app.moneytracker.core.Categories.TRANSFER || e.refund != null && e.counted == 0L -> Palette.Muted
    e.pence > 0 -> Palette.Green
    else -> Palette.Red
}

@Composable
fun Empty(icon: ImageVector, title: String, hint: String, action: String? = null, onAction: (() -> Unit)? = null, short: String? = null) =
    EmptyState(icon, title, hint, action, onAction, short)

/** Sideways swipes step the period, like the arrows. */
/**
 * Swipe right for the previous period, left for the next. The gesture handler lives as long as the
 * screen, so it always calls the latest [onStep]: an old one would step from the period first shown.
 */
fun Modifier.swipeToStep(onStep: (Long) -> Unit): Modifier = composed {
    val step by rememberUpdatedState(onStep)
    pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { if (total > 120) step(-1) else if (total < -120) step(1) },
            onHorizontalDrag = { _, x -> total += x },
        )
    }
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).card().padding(16.dp), content = content)
}

/**
 * A sheet that rises from the bottom and can be typed in. Material's ModalBottomSheet never took the
 * keyboard's focus in this app (the activity's window kept it), so its text boxes could not be typed in;
 * a dialog window gets focus like the password prompt does. Tapping above the sheet or Back closes it.
 */
@Composable
fun TypingSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    KeyboardAway()
    // The dialog is given the same things every time, so it is not set up again with each letter typed: that
    // changed how its window makes room for the keyboard and back, and what was typed in jumped up and down.
    val close by rememberUpdatedState(onDismiss)
    val inside by rememberUpdatedState(content)
    val dismiss = remember { { close() } }
    val properties = remember { androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false) }
    val body: @Composable () -> Unit = remember { { SheetBody(dismiss) { inside() } } }
    androidx.compose.ui.window.Dialog(dismiss, properties, body)
}

/**
 * Whatever was being typed in before this opened is let go, so the keyboard does not come back by itself
 * when this closes. The keyboard opens only when a text box is tapped.
 */
@Composable
fun KeyboardAway() {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    DisposableEffect(focus) { focus.clearFocus(true); onDispose { focus.clearFocus(true) } }
}

@Composable
private fun SheetBody(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    run {
        val nobody = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        // Only resized for the keyboard: left to itself, Android may slide the window up as well, away from what is typed.
        val window = (androidx.compose.ui.platform.LocalView.current.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        LaunchedEffect(window) {
            @Suppress("DEPRECATION") window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            // As large as the screen, not as its contents: sized by its contents, Android measures it at full height and
            // then above the keyboard each time something changes, and what was scrolled into view slides under the keyboard.
            window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
        }
        // Pulled down by its handle, or from the top of what it holds, the sheet follows the finger and closes
        // when let go far enough down (or flicked); otherwise it slides back.
        var pulled by remember { mutableFloatStateOf(0f) }
        val scope = rememberCoroutineScope()
        val closeAt = with(androidx.compose.ui.platform.LocalDensity.current) { 110.dp.toPx() }
        val settle: (Float) -> Unit = { speed ->
            if (pulled > closeAt || (pulled > 0f && speed > 1800f)) onDismiss()
            else scope.launch { androidx.compose.animation.core.animate(pulled, 0f) { v, _ -> pulled = v } }
        }
        val pull = remember {
            object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
                override fun onPreScroll(available: androidx.compose.ui.geometry.Offset,
                                         source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    // Pushing back up first lifts the sheet, then scrolls its contents.
                    if (available.y < 0 && pulled > 0f) {
                        val used = maxOf(available.y, -pulled)
                        pulled += used
                        return androidx.compose.ui.geometry.Offset(0f, used)
                    }
                    return androidx.compose.ui.geometry.Offset.Zero
                }

                override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset,
                                          source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                    // Contents already at the top: the rest of a downward drag moves the sheet.
                    if (available.y > 0 && source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) {
                        pulled += available.y
                        return androidx.compose.ui.geometry.Offset(0f, available.y)
                    }
                    return androidx.compose.ui.geometry.Offset.Zero
                }

                override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                    if (pulled <= 0f) return androidx.compose.ui.unit.Velocity.Zero
                    settle(available.y)
                    return available
                }
            }
        }
        Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().clickable(nobody, null, onClick = onDismiss).imePadding(), contentAlignment = Alignment.BottomCenter) {
            androidx.compose.material3.Surface(color = Palette.Surface,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(0.92f).wrapContentHeight(Alignment.Bottom)
                    .offset { androidx.compose.ui.unit.IntOffset(0, pulled.toInt()) }
                    .nestedScroll(pull)
                    .clickable(nobody, null) {}) {
                Column(Modifier.navigationBarsPadding()) {
                    // The handle from the design: drag it down to close the sheet.
                    Box(Modifier.fillMaxWidth().testTag("sheet handle")
                        .draggable(rememberDraggableState { d -> pulled = (pulled + d).coerceAtLeast(0f) },
                            androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { v -> settle(v) })
                        .padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(32.dp, 4.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(Palette.Muted.copy(alpha = 0.5f)))
                    }
                    content()
                }
            }
        }
        // At the top, clear of the sheet's own buttons. Beside what closes the sheet, not in it: all in there is read out as one.
        Messages.InSheet(Modifier.align(Alignment.TopCenter).statusBarsPadding())
        }
    }
}
