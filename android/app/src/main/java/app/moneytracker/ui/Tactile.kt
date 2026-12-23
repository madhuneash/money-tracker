package app.moneytracker.ui

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.Money
import java.time.LocalDateTime

private val PopShape = RoundedCornerShape(14.dp)

/**
 * The main button: a platinum face on a hard navy block. Pressed, the face sinks into the block (the
 * offset closes and it shrinks a little, on a spring) with a sharp tick.
 */
@Composable
fun PopButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    shape: Shape = PopShape,
    content: @Composable RowScope.() -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptic = rememberHaptic()
    val depth = 4.dp
    val sink by animateDpAsState(if (pressed || !enabled) 0.dp else depth, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh), label = "sink")
    val squeeze by animateFloatAsState(if (pressed) 0.96f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh), label = "squeeze")
    LaunchedEffect(pressed) { if (pressed) haptic(if (danger) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove) }
    val face = if (danger) Palette.Red else Palette.Platinum
    val ink = if (danger) Color.White else Palette.OnPlatinum
    val block = if (SchemeIsDark) Palette.Deep else Color(0xFF94A3B8)
    Box(modifier.scale(squeeze).alpha(if (enabled) 1f else 0.4f).padding(end = depth, bottom = depth), propagateMinConstraints = true) {
        // The block the face presses into.
        Box(Modifier.matchParentSize().offset { IntOffset(depth.roundToPx(), depth.roundToPx()) }.clip(shape).background(block))
        Row(
            Modifier.offset { IntOffset((depth - sink).roundToPx(), (depth - sink).roundToPx()) }
                .clip(shape).background(face)
                .then(if (!danger) Modifier.border(1.dp, Color.White.copy(alpha = if (SchemeIsDark) 0.5f else 0.15f), shape) else Modifier)
                .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
                .defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides ink,
                androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, color = ink)) {
                content()
            }
        }
    }
}

/** The quieter button: an outline of silver, with the same press. */
@Composable
fun GhostButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val haptic = rememberHaptic()
    val squeeze by animateFloatAsState(if (pressed) 0.96f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessHigh), label = "squeeze")
    LaunchedEffect(pressed) { if (pressed) haptic(HapticFeedbackType.TextHandleMove) }
    Row(
        modifier.scale(squeeze).alpha(if (enabled) 1f else 0.4f).clip(PopShape)
            .background(if (pressed) Palette.CardHigh else Color.Transparent)
            .border(1.dp, Palette.EdgeBright.copy(alpha = 0.6f), PopShape)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Palette.Text,
            androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.labelLarge.copy(color = Palette.Text)) { content() }
    }
}

/** A section label: small capitals, widely spaced, in silver-grey. */
@Composable
fun MicroHeader(text: String, modifier: Modifier = Modifier, color: Color = Palette.Muted) {
    Text(text.uppercase(java.util.Locale.UK), modifier, color = color, style = MaterialTheme.typography.labelSmall)
}

/** The label above a group of cards or rows, on the page's one left margin. */
@Composable
fun SectionHead(text: String, color: Color = Palette.Muted) =
    MicroHeader(text, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp), color)

/** A button that is only words. It has no inner margin, so it lines up with the text above and the amounts beside it. */
@Composable
fun TextLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Palette.Text,
             icon: ImageVector? = null, trailing: ImageVector? = null, minHeight: Dp = 40.dp) {
    Row(modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .defaultMinSize(minHeight = minHeight), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, Modifier.size(16.dp), tint = color); Spacer(Modifier.width(6.dp)) }
        FitText(text, color = color, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
        trailing?.let { Icon(it, null, Modifier.size(20.dp), tint = color) }
    }
}

/** Chips that wrap, with the same gap across and down. */
@Composable
fun ChipFlow(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    CompositionLocalProvider(androidx.compose.material3.LocalMinimumInteractiveComponentSize provides 40.dp) {
        androidx.compose.foundation.layout.FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** A figure with its name: the name on the left, the amount at the right edge, so amounts line up down a list. */
@Composable
fun LedgerLine(label: String, amount: String, color: Color = Palette.Text, strong: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (strong) MicroHeader(label, Modifier.weight(1f))
        else Text(label, Modifier.weight(1f), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        Text(amount, color = color, maxLines = 1, style = if (strong) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium)
    }
}

/** Money in above money out, both ending at the right edge. */
@Composable
fun InOut(income: Long, outcome: Long, style: androidx.compose.ui.text.TextStyle, saved: Long = 0) {
    Column(horizontalAlignment = Alignment.End) {
        Text(Money.format(income), color = if (income > 0) Palette.Green else Palette.Muted, style = style, maxLines = 1)
        Text(Money.format(-outcome), color = if (outcome > 0) Palette.Red else Palette.Muted, style = style, maxLines = 1)
        if (saved != 0L) Text(Money.format(-saved), color = Palette.Savings, style = style, maxLines = 1)
    }
}

/** A card: the navy card colour with a thin silver edge, its only line. */
fun Modifier.silverCard(fill: Color, edge: Color, shape: Shape = RoundedCornerShape(20.dp), width: Dp = 1.dp): Modifier =
    clip(shape).background(fill).border(width, edge, shape)

@Composable
fun Modifier.card(picked: Boolean = false, shape: Shape = MaterialTheme.shapes.large): Modifier =
    silverCard(Palette.Card, if (picked) Palette.EdgeBright else Palette.Edge, shape, if (picked) 2.dp else 1.dp)

/** A money card: navy fading to a lighter navy, with a hairline of brushed silver along its top. */
@Composable
fun Modifier.moneyCard(shape: Shape = MaterialTheme.shapes.large): Modifier {
    val top = Palette.Silver
    return clip(shape).background(Brush.verticalGradient(listOf(Palette.CardHigh, Palette.Card)))
        .border(1.dp, Palette.Edge, shape)
        .drawWithContent { drawContent(); drawRect(top, size = androidx.compose.ui.geometry.Size(size.width, 1.5.dp.toPx()), alpha = 0.8f) }
}

/** A sideways shake, for a wrong PIN: four swings in about a third of a second. */
suspend fun Animatable<Float, *>.shake() {
    for (x in listOf(-12f, 12f, -9f, 9f, -4f, 0f)) animateTo(x, tween(55))
}

// ---------------------------------------------------------------- privacy and notices

/** The eye in the top bar: hides every amount as dots. Kept in plain preferences; it holds no money. */
object Privacy {
    fun load(c: Context) { Money.hidden = c.getSharedPreferences("look", Context.MODE_PRIVATE).getBoolean("hidden", false) }
    fun toggle(c: Context) {
        Money.hidden = !Money.hidden
        c.getSharedPreferences("look", Context.MODE_PRIVATE).edit().putBoolean("hidden", Money.hidden).apply()
    }
}

/** One message in the bell: alerts, bills, syncs and imports. */
data class Notice(val id: Long, val icon: ImageVector, val title: String, val detail: String, val at: LocalDateTime, val read: Boolean = false)

/**
 * The bell's list. Notices can name amounts, so they live in memory only and go when the app locks;
 * nothing is written to storage.
 */
object Notices {
    val all = mutableStateListOf<Notice>()
    private var next = 1L
    val unread: Int get() = all.count { !it.read }

    fun post(icon: ImageVector, title: String, detail: String = "") {
        // The same message twice in a row is said once.
        if (all.firstOrNull()?.let { it.title == title && it.detail == detail } == true) return
        all.add(0, Notice(next++, icon, title, detail, LocalDateTime.now()))
        while (all.size > 50) all.removeAt(all.lastIndex)
    }
    fun markAllRead() { for (i in all.indices) all[i] = all[i].copy(read = true) }
    fun dismiss(id: Long) { all.removeAll { it.id == id } }
    fun clear() { all.clear() }
}

/** A tiny label pill, such as the sync state in the top bar. */
@Composable
fun StatusPill(text: String, dot: Color, modifier: Modifier = Modifier) {
    Row(modifier.clip(RoundedCornerShape(50)).background(Palette.CardHigh).border(1.dp, Palette.Edge, RoundedCornerShape(50))
        .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).clip(RoundedCornerShape(50)).background(dot))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, letterSpacing = 0.8.sp, color = Palette.Text, maxLines = 1, softWrap = false)
    }
}

/** An icon with a coloured tile behind it, for notices and settings rows. */
@Composable
fun IconTile(icon: ImageVector, tint: Color = Palette.Text) {
    Box(Modifier.size(40.dp).silverCard(Palette.CardHigh, Palette.Edge, RoundedCornerShape(12.dp)), Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
    }
}

/** The laptop link as the top bar's pill shows it. Set by the sync itself; nothing is stored. */
object SyncState {
    enum class Kind { NOT_PAIRED, SYNCING, LIVE, OFFLINE }
    var kind by mutableStateOf(Kind.NOT_PAIRED)
}

/** True for the page that is showing; a page beside it, drawn while swiping, leaves the top bar alone. */
val LocalPageActive = staticCompositionLocalOf { true }
