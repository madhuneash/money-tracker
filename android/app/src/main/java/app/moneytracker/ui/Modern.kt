package app.moneytracker.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- screen state above any one screen

/** One action in the selection bar: an icon, a name, and what it does with the selected ids. */
class BulkAction(val icon: ImageVector, val label: String, val run: (List<String>) -> Unit)

/** Long-press selection, rows hidden while their Undo is offered, and the snackbar that offers it. */
object Ui {
    var selectScope by mutableStateOf("")
    val selected = mutableStateListOf<String>()
    var bulk by mutableStateOf<List<BulkAction>>(emptyList())
    var allIds by mutableStateOf<List<String>>(emptyList())
    val selecting: Boolean get() = selected.isNotEmpty()

    /** Picks or unpicks [id] in the list [scope]; [all] is every id that list shows, for "select all". */
    fun toggle(scope: String, id: String, actions: List<BulkAction>, all: List<String>) {
        if (selectScope != scope) { selected.clear(); selectScope = scope }
        bulk = actions
        allIds = all
        if (id in selected) selected.remove(id) else selected.add(id)
    }

    fun isSelected(scope: String, id: String) = selectScope == scope && id in selected
    fun selectAll() { allIds.filter { it !in selected }.forEach { selected.add(it) } }
    fun clearSelection() { selected.clear(); selectScope = "" }

    /** The one swiped row that is showing its button; opening another closes it. */
    var openRow by mutableStateOf<Any?>(null)
    /** The calendar fills the screen to its last week, so the Add button steps aside for it. */
    var hideAdd by mutableStateOf(false)
    /** Reading down a list: the Add button would cover its amounts, so it goes until the list is pulled back. */
    var readingDown by mutableStateOf(false)

    val hidden = mutableStateListOf<String>()
    var snack: SnackbarHostState? = null
    var scope: CoroutineScope? = null

    /** Hides [ids] now, shows [message] with Undo, and runs [commit] only if Undo goes untapped. */
    fun undoable(ids: List<String>, message: String, commit: () -> Unit) {
        val host = snack
        val sc = scope
        if (host == null || sc == null) { commit(); return }
        hidden.addAll(ids)
        sc.launch {
            val r = host.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Short)
            if (r != SnackbarResult.ActionPerformed) {
                commit()
                delay(3000) // until the reloaded list no longer has them
            }
            hidden.removeAll(ids)
        }
    }

    /** The current screen's buttons for the top bar; set and cleared by [BarActions]. */
    var actions by mutableStateOf<(@Composable RowScope.() -> Unit)?>(null)
}

/** Puts [content] in the top bar while the calling screen is shown. */
@Composable
fun BarActions(content: @Composable RowScope.() -> Unit) {
    val latest by rememberUpdatedState(content)
    val mine = remember { val f: @Composable RowScope.() -> Unit = { latest(this) }; f }
    val active = LocalPageActive.current
    DisposableEffect(active) {
        if (active) Ui.actions = mine
        onDispose { if (Ui.actions === mine) Ui.actions = null }
    }
}

// ---------------------------------------------------------------- sheets and inputs

/**
 * A form or question rising from the bottom, with a drag handle. It takes AlertDialog's parameter names, so a
 * dialog becomes a sheet by its name alone. Built on [TypingSheet], whose window takes the keyboard.
 */
@Composable
fun FormSheet(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    TypingSheet(onDismissRequest) {
        Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
            icon?.let { Box(Modifier.padding(bottom = 12.dp)) { it() } }
            title?.let {
                ProvideTextStyle(MaterialTheme.typography.headlineSmall) { it() }
                Spacer(Modifier.height(12.dp))
            }
            text?.let { ProvideTextStyle(MaterialTheme.typography.bodyLarge) { it() } }
            Spacer(Modifier.height(20.dp))
            // With large text the two may not fit side by side: then one goes below the other, never onto two lines.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

/**
 * An outlined text box with a floating label and a ✕ that clears it. No ✕ on hidden text (PINs, passwords)
 * or when the box has its own trailing icon. It takes OutlinedTextField's parameter names.
 */
@Composable
fun InputField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    shape: Shape = MaterialTheme.shapes.medium,
    textStyle: androidx.compose.ui.text.TextStyle = LocalTextStyle.current,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    /** Off for narrow boxes, where the clear button would leave no room to read what is typed. */
    clearable: Boolean = true,
) {
    val clear: (@Composable () -> Unit)? = trailingIcon ?: if (clearable && enabled && !readOnly && value.isNotEmpty() && visualTransformation == VisualTransformation.None) {
        { IconButton({ onValueChange("") }) { Icon(Icons.Rounded.Close, "Clear", tint = Palette.Muted) } }
    } else null
    OutlinedTextField(value, onValueChange, modifier, enabled = enabled, readOnly = readOnly, label = label, placeholder = placeholder, leadingIcon = leadingIcon,
        trailingIcon = clear, supportingText = supportingText, isError = isError, visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions, keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines, shape = shape,
        textStyle = textStyle, prefix = prefix, suffix = suffix)
}

/** Up to five of [options] that contain what was typed, the ones starting with it first. */
fun suggest(typed: String, options: List<String>): List<String> {
    val t = typed.trim()
    if (t.isEmpty()) return emptyList()
    return options.asSequence().filter { it.isNotBlank() && !it.equals(t, ignoreCase = true) && it.contains(t, ignoreCase = true) }
        .sortedBy { if (it.startsWith(t, ignoreCase = true)) 0 else 1 }.distinctBy { it.lowercase() }.take(5).toList()
}

/** The drop-down of [matches] under a text box, the typed part in bold; a tap fills the box. */
@Composable
fun Suggestions(typed: String, matches: List<String>, onPick: (String) -> Unit) {
    val haptic = LocalHapticFeedback.current
    AnimatedVisibility(matches.isNotEmpty()) {
        Surface(shape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface, modifier = Modifier.fillMaxWidth()) {
            Column {
                for (m in matches) Row(Modifier.fillMaxWidth().clickable { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); onPick(m) }
                    .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.NorthWest, null, tint = Palette.Muted, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(bold(m, typed.trim()), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

private fun bold(name: String, typed: String) = buildAnnotatedString {
    val at = name.indexOf(typed, ignoreCase = true)
    if (at < 0 || typed.isEmpty()) { append(name); return@buildAnnotatedString }
    append(name.substring(0, at))
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(name.substring(at, at + typed.length)) }
    append(name.substring(at + typed.length))
}

/** A text box that suggests earlier entries as you type, in a card attached under it. */
@Composable
fun AutoField(value: String, onValueChange: (String) -> Unit, options: List<String>, modifier: Modifier = Modifier,
              label: (@Composable () -> Unit)? = null, placeholder: (@Composable () -> Unit)? = null) {
    val matches = remember(value, options) { suggest(value, options) }
    Column(modifier) {
        InputField(value, onValueChange, Modifier.fillMaxWidth(), label = label, placeholder = placeholder, singleLine = true,
            shape = if (matches.isNotEmpty()) RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp) else MaterialTheme.shapes.medium)
        Suggestions(value, matches, onValueChange)
    }
}

// ---------------------------------------------------------------- loading and empty

/** A soft shimmer sweeping across placeholder shapes, while content loads. */
@Composable
fun shimmerBrush(): Brush {
    val base = MaterialTheme.colorScheme.surfaceContainerHighest
    val shine = MaterialTheme.colorScheme.surfaceContainerLow
    val x by rememberInfiniteTransition(label = "shimmer").animateFloat(-400f, 1400f, infiniteRepeatable(tween(1200)), label = "x")
    return Brush.linearGradient(listOf(base, shine, base), start = Offset(x, 0f), end = Offset(x + 400f, 200f))
}

/** Placeholder rows in the shape of payments: a badge, two lines of text and an amount. */
@Composable
fun Loading(rows: Int = 6) {
    val brush = shimmerBrush()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        repeat(rows) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(brush))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Box(Modifier.fillMaxWidth(0.6f).height(14.dp).clip(CircleShape).background(brush))
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth(0.35f).height(10.dp).clip(CircleShape).background(brush))
                }
                Box(Modifier.width(64.dp).height(14.dp).clip(CircleShape).background(brush))
            }
        }
    }
}

/** A large icon in a tinted circle, one plain sentence, and a button for the next step when there is one. */
@Composable
fun EmptyState(icon: ImageVector, title: String, hint: String, action: String? = null, onAction: (() -> Unit)? = null,
               /** Said instead where [action] does not fit on one line. */ short: String? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(88.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(hint, color = Palette.Muted, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(20.dp))
            Button(onAction, shape = CircleShape) { ButtonText(action, *listOfNotNull(short).toTypedArray()) }
        }
    }
}

// ---------------------------------------------------------------- gestures

@Composable
fun rememberHaptic(): (HapticFeedbackType) -> Unit {
    val h = LocalHapticFeedback.current
    return remember(h) { { t -> h.performHapticFeedback(t) } }
}

/** What a swipe does: shown on the coloured tile under the row as it moves. */
class SwipeAction(val icon: ImageVector, val label: String, val color: Color, val run: () -> Unit)

/**
 * A row that can be swiped: right for [startAction], left for [endAction]. A swipe does nothing by itself: the
 * row stays open on a button, and only a tap on that button acts. A tap on the row, or opening another, closes it.
 */
@Composable
fun SwipeRow(key: Any, startAction: SwipeAction?, endAction: SwipeAction?, content: @Composable () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val offset = remember(key) { Animatable(0f) }
    val full = with(LocalDensity.current) { 104.dp.toPx() }
    val mine = remember(key) { Any() }
    suspend fun settle(to: Float) = offset.animateTo(to, spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)).let { }
    LaunchedEffect(Ui.openRow, Ui.selecting) { if (offset.value != 0f && (Ui.openRow !== mine || Ui.selecting)) settle(0f) }
    DisposableEffect(key) { onDispose { if (Ui.openRow === mine) Ui.openRow = null } }
    fun act(action: SwipeAction) { Ui.openRow = null; scope.launch { settle(0f) }; action.run() }
    Box(Modifier.fillMaxWidth().draggable(
        rememberDraggableState { by ->
            val low = if (endAction != null) -full else 0f
            val high = if (startAction != null) full else 0f
            scope.launch { offset.snapTo((offset.value + by).coerceIn(low, high)) }
        },
        Orientation.Horizontal, enabled = !Ui.selecting && (startAction != null || endAction != null),
        onDragStopped = {
            val open = kotlin.math.abs(offset.value) > full * 0.5f
            if (open) { haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); Ui.openRow = mine }
            else if (Ui.openRow === mine) Ui.openRow = null
            settle(if (!open) 0f else if (offset.value > 0) full else -full)
        },
    )) {
        val action = if (offset.value > 0) startAction else if (offset.value < 0) endAction else null
        if (action != null) Box(Modifier.matchParentSize()) {
            val shown = with(LocalDensity.current) { kotlin.math.abs(offset.value).toDp() }
            Column(Modifier.align(if (offset.value > 0) Alignment.CenterStart else Alignment.CenterEnd).width(shown).fillMaxHeight()
                .padding(4.dp).clip(MaterialTheme.shapes.medium).background(action.color).clickable { act(action) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                // Dark words on a pale button (light theme), white on a deep one.
                val on = if (action.color.compositeOver(MaterialTheme.colorScheme.background).luminance() > 0.4f) Color(0xFF0B132B) else Color.White
                Icon(action.icon, null, tint = on)
                Text(action.label, color = on, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }
        }
        Box(Modifier.offset { IntOffset(offset.value.roundToInt(), 0) }) {
            content()
            // While open, a tap on the row closes it instead of opening the payment.
            if (offset.value != 0f) Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, indication = null) {
                Ui.openRow = null; scope.launch { settle(0f) }
            })
        }
    }
}

/** Tap to open; long-press (with a buzz) to start selecting; while selecting, taps pick and unpick. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.selectableRow(selecting: Boolean, onOpen: () -> Unit, onToggle: () -> Unit, haptic: (HapticFeedbackType) -> Unit): Modifier =
    combinedClickable(
        onClick = { if (selecting) onToggle() else onOpen() },
        onLongClick = { haptic(HapticFeedbackType.LongPress); onToggle() },
    )

/** The round check that springs in beside a picked row. */
@Composable
fun SelectCheck(selected: Boolean, selecting: Boolean) {
    AnimatedVisibility(selecting, enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn(), exit = scaleOut() + fadeOut()) {
        val bg by animateColorAsState(if (selected) Palette.Platinum else Color.Transparent, label = "check")
        Box(Modifier.padding(end = 12.dp).size(26.dp).clip(CircleShape).background(bg)
            .then(if (selected) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)), Alignment.Center) {
            if (selected) Icon(Icons.Rounded.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
        }
    }
}

/** A list row that can be picked by long-press: it tints and shrinks a little when picked. */
@Composable
fun SelectableRow(scope: String, id: String, all: List<String>, actions: List<BulkAction>, onOpen: () -> Unit,
                  content: @Composable RowScope.() -> Unit) {
    val haptic = rememberHaptic()
    val selecting = Ui.selecting && Ui.selectScope == scope
    val picked = Ui.isSelected(scope, id)
    val bg by animateColorAsState(if (picked) Palette.CardHigh else Palette.Background, label = "row")
    val edge by animateColorAsState(if (picked) Palette.EdgeBright else Color.Transparent, label = "edge")
    val shrink by animateFloatAsState(if (picked) 0.97f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "pick")
    // A picked row gets a bright silver edge.
    Row(Modifier.fillMaxWidth().scale(shrink).padding(horizontal = 8.dp).silverCard(bg, edge, MaterialTheme.shapes.large, 2.dp)
        .selectableRow(selecting, onOpen, { Ui.toggle(scope, id, actions, all) }, haptic).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SelectCheck(picked, selecting)
        content()
    }
}

/** Opens the phone's share sheet with plain text; nothing is sent unless the person picks an app. */
fun shareText(ctx: android.content.Context, title: String, lines: List<String>) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
        .putExtra(android.content.Intent.EXTRA_SUBJECT, title)
        .putExtra(android.content.Intent.EXTRA_TEXT, (listOf(title) + lines).joinToString("\n"))
    ctx.startActivity(android.content.Intent.createChooser(send, title).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}
