package app.moneytracker.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

/** The privacy eye, the bell and the settings gear, on the right of every page's top bar. */
@Composable
fun TopChrome(onBell: () -> Unit, onGear: () -> Unit) {
    val context = LocalContext.current
    val haptic = rememberHaptic()
    IconButton({ haptic(HapticFeedbackType.SegmentTick); Privacy.toggle(context) }) {
        Crossfade(Money.hidden, label = "eye") { hidden ->
            Icon(if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (hidden) "Show amounts" else "Hide amounts")
        }
    }
    IconButton(onBell) {
        BadgedBox(badge = {
            if (Notices.unread > 0) Badge(containerColor = Palette.Red, contentColor = androidx.compose.ui.graphics.Color.White) { Text("${minOf(Notices.unread, 9)}") }
        }) { Icon(Icons.Rounded.Notifications, "Notifications") }
    }
    IconButton(onGear) { Icon(Icons.Rounded.Settings, "Settings") }
}

/** Live, syncing, offline or not paired: the laptop link at a glance. */
@Composable
fun SyncPill(modifier: Modifier = Modifier) {
    val (text, dot) = when (SyncState.kind) {
        SyncState.Kind.LIVE -> "LIVE" to Palette.Green
        SyncState.Kind.SYNCING -> "SYNCING" to Palette.Steel
        SyncState.Kind.OFFLINE -> "OFFLINE" to Palette.Amber
        SyncState.Kind.NOT_PAIRED -> "ON PHONE" to Palette.Muted
    }
    StatusPill(text, dot, modifier.height(32.dp)) // as tall as the country chips beside it
}

private val WHEN = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.UK)

/** The notification centre: newest first, swipe one away, or mark them all read. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoticeSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismiss, containerColor = Palette.Deep, dragHandle = { BottomSheetDefaults.DragHandle(color = Palette.Muted) }) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Notifications", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            if (Notices.all.any { !it.read }) TextButton({ Notices.markAllRead() }) { Text("Mark all read", color = Palette.Text) }
        }
        if (Notices.all.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp)) {
                EmptyState(Icons.Rounded.NotificationsNone, "All quiet", "Imports, bills, syncs and budget alerts show up here.")
            }
        } else LazyColumn(Modifier.heightIn(max = 520.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(Notices.all, key = { it.id }) { n ->
                SwipeRow(n.id, startAction = null, endAction = SwipeAction(Icons.Rounded.Close, "Dismiss", Palette.Red) { Notices.dismiss(n.id) }) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).card(picked = !n.read).padding(12.dp),
                        verticalAlignment = Alignment.Top) {
                        IconTile(n.icon, if (n.read) Palette.Muted else Palette.Platinum)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(n.title, fontWeight = if (n.read) FontWeight.Normal else FontWeight.SemiBold)
                            if (n.detail.isNotBlank()) Text(n.detail, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                            Text(n.at.format(WHEN), color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

/** What the + button offers: a photo of the bill, photos taken earlier, or typing the payment in. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(reading: Boolean, onDismiss: () -> Unit, onTake: () -> Unit, onPick: () -> Unit, onType: () -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Palette.Deep,
        dragHandle = { BottomSheetDefaults.DragHandle(color = Palette.Muted) }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Add a transaction", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 4.dp))
            AddChoice(Icons.Rounded.PhotoCamera, "Take bill photo", "Bill photo", if (reading) "Reading a bill" else "Reads the shop, total and items", if (reading) "Reading" else "Reads it for you", !reading, onTake)
            AddChoice(Icons.Rounded.PhotoLibrary, "Choose bill photos", "Saved photos", if (reading) "Reading a bill" else "Up to 10 from your phone", if (reading) "Reading" else "Up to 10", !reading, onPick)
            AddChoice(Icons.Rounded.Edit, "Type it in", "Type it in", "For cash, or with no bill", "Cash, no bill", true, onType)
        }
    }
}

@Composable
private fun AddChoice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, shortTitle: String, detail: String, shortDetail: String, enabled: Boolean, onClick: () -> Unit) {
    val haptic = rememberHaptic()
    Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.4f).card()
        .clickable(enabled, role = androidx.compose.ui.semantics.Role.Button) { haptic(HapticFeedbackType.ContextClick); onClick() }
        .padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, Palette.Platinum)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            FitText(title, shortTitle, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
            FitText(detail, shortDetail, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
    }
}

/** Tap a payment's category badge: pick another category here, without opening the payment. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategorySwapSheet(e: Entry, categories: List<String>, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val haptic = rememberHaptic()
    ModalBottomSheet(onDismiss, containerColor = Palette.Deep, dragHandle = { BottomSheetDefaults.DragHandle(color = Palette.Muted) }) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            MicroHeader("Change category")
            Text(e.note.ifBlank { e.description }, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Money.format(e.pence, true), color = amountColour(e), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in categories) {
                    val now = c == e.category
                    Row(Modifier.silverCard(if (now) Palette.Platinum else Palette.CardHigh, if (now) Palette.EdgeBright else Palette.Edge, RoundedCornerShape(50))
                        .clickable { haptic(HapticFeedbackType.SegmentTick); if (!now) onPick(c) else onDismiss() }
                        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(categoryIcon(c), null, Modifier.size(16.dp), tint = if (now) Palette.OnPlatinum else Palette.Text)
                        Spacer(Modifier.width(6.dp))
                        Text(c, color = if (now) Palette.OnPlatinum else Palette.Text, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** Settings, opened from the gear: its own page with a back arrow. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPage(session: Session, laptop: @Composable () -> Unit, toast: (String) -> Unit, onBack: () -> Unit) {
    val snackbar = remember { SnackbarHostState() }
    Messages.From(snackbar)
    val scope = rememberCoroutineScope()
    Scaffold(
        containerColor = Palette.Background,
        topBar = {
            TopAppBar(title = { Text("Settings") },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.Background))
        },
        snackbarHost = { if (Messages.sheets == 0) Messages.Bar(snackbar) },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
            SettingsScreen(session, laptop) { m -> scope.launch { snackbar.say(m) } }
        }
    }
}

/** Shows a short message in place of the one before, not after it. One with a button, such as Undo, keeps its time. */
suspend fun SnackbarHostState.say(message: String) {
    currentSnackbarData?.takeIf { it.visuals.actionLabel == null }?.dismiss()
    showSnackbar(message)
}

/** One statement in the import queue, as it is read. */
data class Staged(val name: String, val status: Status, val detail: String = "") {
    enum class Status(val label: String) { WAITING("WAITING"), READING("READING"), PASSWORD("NEEDS PASSWORD"), QUESTION("QUESTION"), DONE("DONE"), FAILED("FAILED"), SKIPPED("SKIPPED") }
}

/** The import queue: each file with its state, so a long batch shows where it is. */
@Composable
fun ImportQueue(queue: List<Staged>) {
    if (queue.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        MicroHeader("Import queue")
        for (s in queue) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Description, null, tint = Palette.Muted, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                if (s.detail.isNotBlank()) Text(s.detail, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
            val tint = when (s.status) {
                Staged.Status.DONE -> Palette.Green; Staged.Status.FAILED -> Palette.Red
                Staged.Status.PASSWORD, Staged.Status.QUESTION -> Palette.Amber; Staged.Status.READING -> Palette.Steel; Staged.Status.WAITING, Staged.Status.SKIPPED -> Palette.Muted
            }
            StatusPill(s.status.label, tint)
        }
        if (queue.any { it.status == Staged.Status.READING }) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
            color = Palette.Platinum, trackColor = Palette.CardHigh)
    }
}

/**
 * Where short messages are shown. A sheet is a window of its own over the page, so while one is open it shows them:
 * on the page behind, "You already have a trip called Goa" was hidden and Save seemed to do nothing.
 */
object Messages {
    var host by mutableStateOf<SnackbarHostState?>(null)
        private set
    var sheets by mutableIntStateOf(0)
        private set

    /** The page whose messages these are, until it goes. */
    @Composable
    fun From(page: SnackbarHostState) = DisposableEffect(page) {
        val before = host
        host = page
        onDispose { if (host === page) host = before }
    }

    /** In an open sheet. */
    @Composable
    fun InSheet(modifier: Modifier) {
        DisposableEffect(Unit) { sheets++; onDispose { sheets-- } }
        host?.let { Bar(it, modifier) }
    }

    @Composable
    fun Bar(from: SnackbarHostState, modifier: Modifier = Modifier) = SnackbarHost(from, modifier) { d ->
        Snackbar(d, shape = MaterialTheme.shapes.medium, containerColor = Palette.Platinum, contentColor = Palette.OnPlatinum, actionColor = Palette.OnPlatinum)
    }
}
