package app.moneytracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified

/*
 * Words that fit any phone. Nothing here knows a model or a width: each row measures its own words, at the
 * reader's own text size, against the room it has. It keeps the full words where they fit, then the short
 * ones, then slightly smaller letters. Labels in one row always change together, so they never look mixed.
 */

/** Which wording to use (0 is the full words) and how much smaller to draw it. */
data class Fit(val form: Int, val scale: Float)

const val SMALLEST = 0.5f

/** The first wording and size that [fits]: full words, full words a touch smaller, short words, then smaller still. */
fun chooseFit(forms: Int, fits: (Int, Float) -> Boolean): Fit {
    for (form in 0 until forms) for (scale in listOf(1f, 0.92f)) if (fits(form, scale)) return Fit(form, scale)
    for (step in 1..7) (0.92f - step * 0.055f).let { if (fits(forms - 1, it)) return Fit(forms - 1, it) }
    return Fit(forms - 1, SMALLEST)
}

fun TextStyle.scaled(by: Float): TextStyle = if (by == 1f) this else copy(
    fontSize = if (fontSize.isSpecified) fontSize * by else fontSize,
    lineHeight = if (lineHeight.isSpecified) lineHeight * by else lineHeight,
    letterSpacing = if (letterSpacing.isSpecified) letterSpacing * by else letterSpacing)

/** Measures one line of words in a style, in pixels. */
@Composable
fun rememberWidths(): (String, TextStyle) -> Int {
    val measurer = rememberTextMeasurer(cacheSize = 32)
    return { words, style -> measurer.measure(words, style, softWrap = false, maxLines = 1).size.width }
}

/** One wording for labels that share [room] equally, [pad] kept clear in each; every label is drawn the same way. */
@Composable
fun rememberEqualFit(forms: List<List<String>>, style: TextStyle, room: Dp, pad: Dp = 0.dp): Fit {
    val widths = rememberWidths()
    val density = LocalDensity.current
    return remember(forms, style, room, pad, density) {
        val each = with(density) { (room / forms[0].size - pad).toPx() }
        chooseFit(forms.size) { f, s -> forms[f].all { widths(it, style.scaled(s)) <= each } }
    }
}

/** A short label still reads out in full to a screen reader. */
fun Modifier.spoken(shown: String, full: String) = if (shown == full) this else semantics { contentDescription = full }

/** One line of words, longest wording first: `FitText("Make it a normal payment", "Make normal")`. */
@Composable
fun FitText(vararg forms: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified,
            align: Alignment = Alignment.Center) {
    val widths = rememberWidths()
    val density = LocalDensity.current
    val words = forms.toList()
    BoxWithConstraints(modifier, contentAlignment = align) {
        val fit = remember(words, style, constraints.maxWidth, density) {
            chooseFit(words.size) { f, s -> widths(words[f], style.scaled(s)) <= constraints.maxWidth }
        }
        Text(words[fit.form], Modifier.spoken(words[fit.form], words[0]), color = color, style = style.scaled(fit.scale), maxLines = 1,
            softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** A button's words, beside its icon if it has one. */
@Composable
fun RowScope.ButtonText(vararg forms: String) = FitText(*forms, modifier = Modifier.weight(1f, fill = false))

/** A chip's words: one line, whatever the name is. */
@Composable
fun ChipText(text: String) = FitText(text, style = MaterialTheme.typography.labelMedium)

/**
 * Round chips in a row, one of them chosen. [forms] gives each wording, longest first. The margins inside the
 * chips give way before the words do; if even the short words are too wide, the row wraps.
 */
@Composable
fun <T> ChoiceChips(options: List<T>, chosen: T, forms: List<(T) -> String>, onPick: (T) -> Unit, modifier: Modifier = Modifier,
                    style: TextStyle = MaterialTheme.typography.labelSmall) {
    val widths = rememberWidths()
    val density = LocalDensity.current
    val words = forms.map { form -> options.map(form) }
    BoxWithConstraints(modifier) {
        val (fit, pad) = remember(words, style, constraints.maxWidth, density) {
            fun wide(form: Int, scale: Float, pad: Dp) = with(density) {
                words[form].sumOf { maxOf(widths(it, style.scaled(scale)) + (pad * 2).roundToPx(), 48.dp.roundToPx()) } + (8.dp * (options.size - 1)).roundToPx()
            } <= constraints.maxWidth
            if (wide(0, 1f, 16.dp)) Fit(0, 1f) to 16.dp
            else chooseFit(words.size) { f, s -> wide(f, s, 11.dp) }.let { it to if (wide(it.form, it.scale, 16.dp)) 16.dp else 11.dp }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEachIndexed { i, o ->
                val on = o == chosen
                Box(Modifier.minimumInteractiveComponentSize().widthIn(min = 48.dp).heightIn(min = 32.dp).clip(RoundedCornerShape(50))
                    .background(if (on) Palette.Platinum else Color.Transparent)
                    .border(1.dp, if (on) Palette.EdgeBright else Palette.Edge, RoundedCornerShape(50))
                    .selectable(on, role = Role.Tab) { onPick(o) }.padding(horizontal = pad, vertical = 6.dp), Alignment.Center) {
                    Text(words[fit.form][i], Modifier.spoken(words[fit.form][i], words[0][i]), color = if (on) Palette.OnPlatinum else Palette.Muted,
                        style = style.scaled(fit.scale), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** Two to four choices that share one long pill equally. */
@Composable
fun <T> Segments(options: List<T>, chosen: T, forms: List<(T) -> String>, onPick: (T) -> Unit, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.labelLarge
    val words = forms.map { form -> options.map(form) }
    BoxWithConstraints(modifier.fillMaxWidth().silverCard(Palette.Card, Palette.Edge, RoundedCornerShape(50)).padding(4.dp)) {
        val fit = rememberEqualFit(words, style, maxWidth, 12.dp)
        Row {
            options.forEachIndexed { i, o ->
                val on = o == chosen
                val bg by androidx.compose.animation.animateColorAsState(if (on) Palette.Platinum else Color.Transparent, label = "segment")
                Box(Modifier.weight(1f).clip(RoundedCornerShape(50)).background(bg).selectable(on, role = Role.Tab) { onPick(o) }
                    .padding(vertical = 10.dp), Alignment.Center) {
                    Text(words[fit.form][i], Modifier.spoken(words[fit.form][i], words[0][i]), color = if (on) Palette.OnPlatinum else Palette.Muted,
                        style = style.scaled(fit.scale), maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

/** Two links or a line and its link: at each edge when they fit side by side, one under the other when not. */
@Composable
fun EdgeRow(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically, content = content)

/** A phone on its side: wide, with too little height for bars above and below. The keyboard opening does not count. */
@Composable
@ReadOnlyComposable
fun isShort(): Boolean = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp && it.screenHeightDp < 520 }

/** Too little height for everything at once: a small phone, or large text on a bigger one. */
@Composable
@ReadOnlyComposable
fun isCramped(): Boolean = LocalConfiguration.current.screenHeightDp / LocalDensity.current.fontScale < 620

/**
 * Controls above a list. Where height is tight they scroll away as the list is read, and come back when it is
 * pulled down again; otherwise they stay.
 */
@Composable
fun HeadAndList(head: @Composable () -> Unit, list: @Composable (Modifier) -> Unit) {
    if (!isCramped()) { Column(Modifier.fillMaxSize()) { head(); list(Modifier.weight(1f)) }; return }
    var tall by remember { mutableIntStateOf(0) }
    var gone by rememberSaveable { mutableFloatStateOf(0f) }
    val scroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource) = if (available.y < 0) move(available.y) else Offset.Zero
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = if (available.y > 0) move(available.y) else Offset.Zero
            fun move(y: Float): Offset { val was = gone; gone = (gone - y).coerceIn(0f, tall.toFloat()); return Offset(0f, was - gone) }
        }
    }
    // The controls can be dragged too: on the smallest screens they are most of what there is to hold.
    val drag = Modifier.draggable(rememberDraggableState { scroll.move(it) }, Orientation.Vertical)
    Layout({ Box(drag) { head() }; Box { list(Modifier.fillMaxSize()) } }, Modifier.fillMaxSize().clipToBounds().nestedScroll(scroll)) { parts, limits ->
        val top = parts[0].measure(limits.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        tall = top.height
        val up = gone.toInt().coerceIn(0, top.height)
        val rest = parts[1].measure(limits.copy(minHeight = 0, maxHeight = (limits.maxHeight - top.height + up).coerceAtLeast(0)))
        layout(limits.maxWidth, limits.maxHeight) { top.place(0, -up); rest.place(0, top.height - up) }
    }
}

/** A fixed column for dates and the like, which grows with the reader's text size. */
@Composable
@ReadOnlyComposable
fun textColumn(width: Dp): Dp = width * LocalDensity.current.fontScale.coerceIn(1f, 1.7f)

/** On tablets and unfolded phones the page stays a readable width, in the middle. */
@Composable
fun PageWidth(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Palette.Background), Alignment.TopCenter) {
        Box(Modifier.widthIn(max = if (isShort()) 960.dp else 680.dp).fillMaxSize()) { content() }
    }
}
