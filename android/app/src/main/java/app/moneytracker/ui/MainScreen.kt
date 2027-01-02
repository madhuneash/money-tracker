package app.moneytracker.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.ui.laptop.secondReading
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import app.moneytracker.data.Importer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A locked statement waiting for its password: [answer] gets the password, or null to skip the file. */
private class PasswordAsk(val file: String, val again: Boolean, val answer: CompletableDeferred<String?> = CompletableDeferred())

/** A statement that needs an answer before it is imported: [found] to be named, or balances to be typed. Null skips the file. */
private class LayoutAsk(val file: String, val found: Importer.Learn?, val why: String = "") {
    val answer = CompletableDeferred<Importer.Answer?>()
    val balances = CompletableDeferred<Pair<Long, Long>?>()
}

private enum class Tab(val icon: ImageVector, val label: String, val short: String = label) {
    // Opens on the chart; the day-by-day list is next.
    STATS(Icons.Rounded.BarChart, "Stats"), HOME(Icons.Rounded.ReceiptLong, "Transactions", "Payments"),
    ACCOUNTS(Icons.Rounded.Storage, "Accounts"), ASK(Icons.Rounded.Android, "Ask")
}

/** The setting that holds the day until which a backup is not suggested again. */
private const val BACKUP_LATER = "backup.later"

/**
 * The Add button steps aside while a list is read downwards, and is back as soon as it is pulled the other way.
 * It goes by the finger, not by how far the list moved: on a page barely taller than the screen that is nothing.
 */
private object AddSteps : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
    override fun onPreScroll(available: androidx.compose.ui.geometry.Offset,
                             source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
        if (available.y < -1f) Ui.readingDown = true else if (available.y > 1f) Ui.readingDown = false
        return androidx.compose.ui.geometry.Offset.Zero
    }
}

@Composable
fun MainScreen(session: Session, gifts: @Composable () -> Unit, laptop: @Composable () -> Unit,
               autoSync: suspend () -> String? = { null }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val toast: (String) -> Unit = { m -> scope.launch { snackbar.say(m) } }
    // Each unlock: sync with the laptop if it can be reached; nothing is said when it cannot.
    LaunchedEffect(Unit) { autoSync()?.let { m -> toast(m); Notices.post(Icons.Rounded.Sync, "Laptop sync", m) } }
    // Notices can name amounts: they go when the app locks.
    DisposableEffect(Unit) { onDispose { Notices.clear() } }
    var queue by remember { mutableStateOf<List<Staged>>(emptyList()) }
    var adding by remember { mutableStateOf(false) }
    var choosingAdd by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Entry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Importer.Result>>(emptyList()) }
    var asking by remember { mutableStateOf<PasswordAsk?>(null) }
    var layoutAsk by remember { mutableStateOf<LayoutAsk?>(null) }
    val importer = remember { Importer(context) }
    val billReader = remember { app.moneytracker.data.BillReader(context) }
    var bills by remember { mutableStateOf<List<BillOutcome>>(emptyList()) }
    var checking by remember { mutableStateOf<app.moneytracker.data.Repository.Pending?>(null) }

    /** A locked PDF asks for its password, as often as it is wrong. */
    suspend fun readPdfBill(uri: Uri, n: Int, known: String?): List<app.moneytracker.core.BillDraft> {
        var password = known
        while (true) try {
            return billReader.readPdf(uri, password)
        } catch (e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
            val ask = PasswordAsk("Bill ${n + 1}", again = password != null)
            asking = ask
            password = ask.answer.await()
            asking = null
            requireNotNull(password) { "Skipped: no password given." }
        }
    }

    // Photos are read one at a time, in memory only; the picker gives no lasting access to them.
    // [afterRead] runs once reading is over, whatever happened: it wipes a photo taken with the camera.
    fun readBills(uris: List<Uri>, pdf: Boolean = false, isPdf: (Uri) -> Boolean = { pdf }, passwords: Map<Uri, String> = emptyMap(),
                  afterRead: () -> Unit = {}): kotlinx.coroutines.Job? {
        val repo = session.repo
        if (repo == null || uris.isEmpty()) { afterRead(); return null }
        return scope.launch {
            busy = true
            toast(if (uris.size == 1) "Reading the bill…" else "Reading ${uris.size} bills…")
            val held = mutableListOf<String>()
            bills = withContext(Dispatchers.IO) {
                try { uris.flatMapIndexed { n, uri ->
                    try {
                        var failed: IllegalArgumentException? = null
                        val own = try { if (isPdf(uri)) readPdfBill(uri, n, passwords[uri]) else listOf(billReader.read(uri)) }
                            catch (e: IllegalArgumentException) { failed = e; emptyList() }
                        // Unclear, and not several bills in one file: the cloud model you turned on tries too, or else the paired laptop's.
                        val second = if (own.size > 1) null else session.cloud.bill(own.firstOrNull(), { billReader.pictures(uri, isPdf(uri), passwords[uri]) }, billReader.seen) {
                            isPdf(uri) && importer.mayBeStatement(uri, passwords[uri]) } ?: session.secondReading(own.firstOrNull(), { billReader.pictures(uri, isPdf(uri), passwords[uri]) }, billReader.seen)
                        val drafts = second?.let { listOf(it) } ?: own.ifEmpty { throw failed ?: IllegalArgumentException("This bill could not be read.") }
                        drafts.map { draft ->
                        val r = repo.saveBill(draft)
                        if (r.waiting.isNotEmpty()) held += r.waiting
                        val title = listOf(draft.shop.ifBlank { "Bill ${n + 1}" }, draft.date, if (draft.total > 0) app.moneytracker.core.Money.format(draft.total) else "")
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        BillOutcome(title, r.status, if (draft.readBy.isNotEmpty() && r.status == "saved") r.note + " Read by ${draft.readBy}." else r.note)
                        }
                    } catch (e: Exception) {
                        listOf(BillOutcome((if (isPdf(uri)) "PDF " else "Photo ") + (n + 1), "error", if (e is java.io.IOException || e is SecurityException) "This file could not be read." else e.message ?: "This bill could not be read."))
                    }
                } } finally { afterRead() }
            }
            session.reload()
            busy = false
            // One to check is opened, so what could not be read can be filled in at once.
            held.singleOrNull()?.let { id -> checking = session.pendingBills.firstOrNull { it.id == id } }
            val saved = bills.count { it.status == "saved" }
            val waiting = bills.count { it.status == "review" }
            val said = listOfNotNull(saved.takeIf { it > 0 }?.let { if (it == 1) "1 bill saved" else "$it bills saved" }, waiting.takeIf { it > 0 }?.let { "$it to check" })
                .joinToString(", ").ifEmpty { ("No bills saved. " + (bills.singleOrNull()?.note ?: "")).trim() }
            toast(listOfNotNull(said, session.cloud.trouble).joinToString(". "))
            session.cloud.trouble = null
            Notices.post(Icons.Rounded.ReceiptLong, if (pdf) "Bill PDFs read" else "Bill photos read", said)
        }
    }
    val pickBills = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { readBills(it) }
    fun choosePhotos() {
        session.holdLock()
        pickBills.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    val pickBillPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { readBills(it.take(20), pdf = true) }

    // The camera app writes one photo into the private cache; it is read, then overwritten and deleted.
    val takeBill = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val (file, uri) = session.shot ?: return@rememberLauncherForActivityResult
        session.shot = null
        if (taken && file.length() > 0) readBills(listOf(uri)) { app.moneytracker.data.Capture.wipe(file) }
        else app.moneytracker.data.Capture.wipe(file)
    }
    fun openCamera() {
        val photo = app.moneytracker.data.Capture.newPhoto(context)
        session.shot = photo
        session.holdLock()
        try {
            takeBill.launch(photo.second)
        } catch (e: android.content.ActivityNotFoundException) {
            app.moneytracker.data.Capture.wipe(photo.first)
            session.shot = null
            toast("No camera app was found. Take a photo with your camera, then use Bill photos.")
        }
    }

    fun importAll(uris: List<Uri>, csvAccount: String?, passwords: Map<Uri, String> = emptyMap()): kotlinx.coroutines.Job? {
        if (session.repo == null || uris.isEmpty()) return null
        return scope.launch {
            busy = true
            val done = mutableListOf<Importer.Result>()
            queue = uris.mapIndexed { n, _ -> Staged("Statement ${n + 1} of ${uris.size}", Staged.Status.WAITING) }
            fun mark(n: Int, s: Staged) { queue = queue.toMutableList().also { it[n] = s } }
            for ((n, uri) in uris.withIndex()) {
                mark(n, queue[n].copy(status = Staged.Status.READING))
                var password = passwords[uri]
                val known = password
                var r = withContext(Dispatchers.IO) { importer.import(session, uri, csvAccount, known) }
                // A locked statement: ask for its password and read it again, as often as it is wrong.
                while (r.needsPassword) {
                    mark(n, Staged(r.name, Staged.Status.PASSWORD))
                    val ask = PasswordAsk(r.name, again = password != null)
                    asking = ask
                    password = ask.answer.await()
                    asking = null
                    if (password == null) { r = r.copy(error = "Skipped: no password given.", needsPassword = false); break }
                    val tried = password
                    r = withContext(Dispatchers.IO) { importer.import(session, uri, csvAccount, tried) }
                }
                // A bank not seen before: ask for balances it does not print, then show what was read before importing it.
                var typed: Pair<Long, Long>? = null
                while (r.needsBalances || r.learn != null || (typed != null && r.error != null)) {
                    mark(n, Staged(r.name, Staged.Status.QUESTION))
                    val ask = LayoutAsk(r.name, r.learn, r.error ?: "")
                    layoutAsk = ask
                    val answer = if (ask.found != null) ask.answer.await() else null
                    val balances = if (ask.found == null) ask.balances.await() else typed
                    layoutAsk = null
                    if (if (ask.found != null) answer == null else balances == null) {
                        r = Importer.Result(r.name, null, 0, 0, "Skipped: nothing was imported."); break
                    }
                    typed = balances
                    val opens = password
                    r = withContext(Dispatchers.IO) { importer.import(session, uri, csvAccount, opens, balances, answer) }
                    if (answer != null) break
                }
                password = null
                done += r
                mark(n, if (r.error?.startsWith("Skipped") == true) Staged(r.name, Staged.Status.SKIPPED, r.error ?: "")
                    else if (r.error != null) Staged(r.name, Staged.Status.FAILED, r.error ?: "")
                    else Staged(r.name, Staged.Status.DONE, "${r.added} new"))
            }
            results = done
            session.reload()
            busy = false
            val added = results.sumOf { it.added }
            val said = if (results.any { it.error?.startsWith("Skipped") == false }) "Some files could not be imported." else "Added $added new transactions."
            toast(said)
            Notices.post(Icons.Rounded.UploadFile, "Statement import finished", said + " " + results.joinToString(", ") { it.name })
        }
    }
    // Android's own picker: the app gets one-time access to the chosen files only.
    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { importAll(it, null) }
    var csvAccount by remember { mutableStateOf<String?>(null) }
    val pickCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importAll(listOf(it), csvAccount) } }

    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val haptic = rememberHaptic()
    // The pages swipe sideways; the bottom bar follows the page, and a tap on it goes there.
    val pager = rememberPagerState { Tab.entries.size }
    val tab = Tab.entries[pager.currentPage]
    fun go(t: Tab) { scope.launch { pager.animateScrollToPage(t.ordinal) } }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var bellOpen by remember { mutableStateOf(false) }
    var swapping by remember { mutableStateOf<Entry?>(null) }
    val unsorted = remember(session.shown) { app.moneytracker.core.Quick.unsorted(session.shown) }
    var sortingOut by remember { mutableStateOf(false) }
    // A backup is suggested on Stats when the last is a month old; "Later" puts it off for two weeks.
    var backingUp by remember { mutableStateOf(false) }
    var putOff by remember { mutableIntStateOf(0) }
    fun dated(key: String) = session.main?.setting(key)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
    val lastBackup = remember(settingsOpen, putOff, session.main) { dated(LAST_BACKUP) }
    val backupDue = remember(lastBackup, putOff, session.entries.size) {
        app.moneytracker.core.Quick.backupDue(session.entries.size, lastBackup, dated(BACKUP_LATER), java.time.LocalDate.now())
    }
    SideEffect { Ui.snack = snackbar; Ui.scope = scope }
    // A new page starts with its large title and nothing picked.
    LaunchedEffect(tab) { Ui.clearSelection(); Ui.readingDown = false; bar.state.heightOffset = 0f; bar.state.contentOffset = 0f }
    // Back first ends a selection, then closes Settings, then returns to Stats, then leaves.
    BackHandler(Ui.selecting) { Ui.clearSelection() }
    BackHandler(settingsOpen && !Ui.selecting) { settingsOpen = false }
    BackHandler(tab != Tab.STATS && !Ui.selecting && !settingsOpen) { go(Tab.STATS) }

    // Payments typed in on this phone can be deleted, with Undo; ones from statements stay.
    val deletePayments: (List<String>) -> Unit = { ids ->
        val chosen = session.shown.filter { it.id in ids && it.typedIn }
        val mine = chosen.map { it.id }
        val kept = ids.size - mine.size
        if (mine.isEmpty()) toast("Payments from statements can't be deleted; only ones added on this phone.")
        else Ui.undoable(mine, (if (mine.size == 1) "Payment deleted" else "${mine.size} payments deleted") +
            (if (kept > 0) " ($kept from statements kept)" else "")) {
            // A bill's gift card part goes with it.
            (mine + chosen.mapNotNull { it.gift?.id }).forEach { session.repo?.deleteManual(it) }; session.reload()
        }
    }
    val sharePayments: (List<String>) -> Unit = { ids ->
        val list = session.shown.filter { it.id in ids }.sortedBy { it.date }
        session.holdLock()
        shareText(context, if (list.size == 1) "1 payment" else "${list.size} payments",
            list.map { "${it.date} · ${it.note.ifBlank { it.description }} · ${app.moneytracker.core.Money.format(it.pence, true, reveal = true)}" })
    }
    // A copy of a payment, dated today, added as one typed in here; Undo deletes the copy.
    val duplicate: (Entry) -> Unit = { e ->
        runCatching { session.repo!!.addManual(java.time.LocalDate.now(), e.account, e.description, e.pence, e.category, e.note) }
            .onSuccess { id ->
                session.reload()
                scope.launch {
                    if (snackbar.showSnackbar("Copied to today", actionLabel = "Undo", duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                        session.repo?.deleteManual(id); session.reload()
                    }
                }
            }.onFailure { toast(it.message ?: "Could not copy it.") }
    }
    // Copying and deleting both ask first; a stray swipe or tap changes nothing.
    var askDelete by remember { mutableStateOf<List<String>>(emptyList()) }
    var askCopy by remember { mutableStateOf<Entry?>(null) }
    // The trips' page: closed (null), every trip (""), or one. A payment opened from it comes back to it.
    var tripsAt by remember { mutableStateOf<String?>(null) }
    var askTrip by remember { mutableStateOf<Pair<Entry, app.moneytracker.core.Trip>?>(null) }
    fun setTrip(ids: List<String>, trip: String, kind: String = "") = runCatching { session.repo!!.setTripPayments(ids, trip, kind); session.reload() }
        .onFailure { toast(it.message ?: "Could not save.") }
    // Shared from another app: looked at once nothing else is being read or asked, then read as what its own
    // figures show it is. Only what they do not show is asked.
    var sorting by remember { mutableStateOf(false) }
    fun List<app.moneytracker.data.Shared.File>.passwords() = mapNotNull { f -> f.password?.let { f.uri to it } }.toMap()
    suspend fun addShared(bills: List<app.moneytracker.data.Shared.File>, statements: List<app.moneytracker.data.Shared.File>, account: String?) {
        importAll(statements.map { it.uri }, account, statements.passwords())?.join()
        readBills(bills.map { it.uri }, isPdf = { u -> bills.any { it.uri == u && it.kind == app.moneytracker.data.Shared.Kind.PDF } },
            passwords = bills.passwords())?.join()
    }
    LaunchedEffect(session.shared) {
        val sent = session.shared ?: return@LaunchedEffect
        snapshotFlow { busy || sorting }.first { !it }
        settingsOpen = false; adding = false; choosingAdd = false; open = null; go(Tab.ACCOUNTS)
        val bills = mutableListOf<app.moneytracker.data.Shared.File>()
        val statements = mutableListOf<app.moneytracker.data.Shared.File>()
        val unsure = mutableListOf<app.moneytracker.data.Shared.File>()
        val csvs = mutableListOf<app.moneytracker.data.Shared.File>()
        busy = true
        try {
            for (f in sent.files) when (f.kind) {
                app.moneytracker.data.Shared.Kind.PHOTO -> bills += f
                app.moneytracker.data.Shared.Kind.CSV -> csvs += f
                app.moneytracker.data.Shared.Kind.OTHER -> unsure += f
                app.moneytracker.data.Shared.Kind.PDF -> {
                    var password: String? = null
                    while (true) {
                        val tried = password
                        val kind = try {
                            withContext(Dispatchers.IO) { importer.kind(f.uri, tried) }
                        } catch (e: com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException) {
                            val ask = PasswordAsk(f.name, again = tried != null)
                            asking = ask
                            password = ask.answer.await()
                            asking = null
                            if (password == null) { toast("Skipped: no password given."); break }
                            continue
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            app.moneytracker.core.FileKind.UNSURE // choosing then says what is wrong with it
                        }
                        val file = app.moneytracker.data.Shared.File(f.uri, f.name, f.kind, tried)
                        when (kind) {
                            app.moneytracker.core.FileKind.BILL -> bills += file
                            app.moneytracker.core.FileKind.STATEMENT -> statements += file
                            app.moneytracker.core.FileKind.UNSURE -> unsure += file
                        }
                        break
                    }
                }
            }
        } finally { busy = false; asking = null }
        sorting = true
        if (sent.leftOut > 0) toast("Only the first ${app.moneytracker.data.Shared.MOST} files were taken. Share the other ${sent.leftOut} afterwards.")
        if (sent.files.isEmpty()) toast("Nothing that can be read was shared.")
        session.sharedToAsk += listOf(unsure, csvs).filter { it.isNotEmpty() }.map { app.moneytracker.data.Shared(it) }
        session.shared = null
        scope.launch { try { addShared(bills, statements, null) } finally { sorting = false } }
    }
    session.sharedToAsk.firstOrNull()?.takeIf { !busy && !sorting }?.let { sent ->
        val accounts = accountsFor(session.country, session.entries)
        fun done() { session.sharedToAsk -= sent }
        ShareSheet(sent, accounts,
            onBill = { files -> done(); scope.launch { addShared(files, emptyList(), null) } },
            onStatement = { files, account -> done(); scope.launch { addShared(emptyList(), files, account) } },
            onClose = ::done)
    }
    val refresh: suspend () -> Unit = { autoSync()?.let { m -> toast(m); Notices.post(Icons.Rounded.Sync, "Laptop sync", m) }; session.reload() }

    // Going somewhere else ends any typing, such as in the search box, so the keyboard goes with it.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    LaunchedEffect(tab, adding, settingsOpen) { focus.clearFocus(true) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { focus.clearFocus(true) }

    val short = isShort()
    val cramped = isCramped()
    if (settingsOpen) {
        SettingsPage(session, laptop, toast, onBack = { settingsOpen = false })
    } else Scaffold(
        // Without its title bar on screen, this would swallow every swipe up.
        modifier = Modifier.nestedScroll(remember { AddSteps }).then(if (short) Modifier else Modifier.nestedScroll(bar.nestedScrollConnection)),
        containerColor = Palette.Background,
        topBar = {
            AnimatedContent(Ui.selecting, transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) }, label = "bar") { picking ->
                if (picking) TopAppBar(
                    title = { FitText("${Ui.selected.size} selected", "${Ui.selected.size}", align = Alignment.CenterStart) },
                    navigationIcon = { IconButton({ Ui.clearSelection() }) { Icon(Icons.Rounded.Close, "Stop selecting") } },
                    actions = {
                        TextButton({ haptic(HapticFeedbackType.SegmentTick); Ui.selectAll() }) { Text("All", color = Palette.Text) }
                        for (act in Ui.bulk) TextButton({ haptic(HapticFeedbackType.Confirm); val ids = Ui.selected.toList(); Ui.clearSelection(); act.run(ids) }) {
                            // The icon alone where the words would crowd out how many are selected.
                            val wordy = LocalConfiguration.current.screenWidthDp >= 350 * LocalDensity.current.fontScale
                            Icon(act.icon, if (wordy) null else act.label, modifier = Modifier.size(if (wordy) 18.dp else 22.dp), tint = Palette.Text)
                            if (wordy) { Spacer(Modifier.width(4.dp)); Text(act.label, color = Palette.Text, maxLines = 1) }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.CardHigh,
                        titleContentColor = Palette.Text, navigationIconContentColor = Palette.Text, actionIconContentColor = Palette.Text),
                )
                // On its side the phone has no height for a title: the side rail names the page, so the country goes here.
                // And with the keyboard up as well, only the question box fits.
                else if (short && tab == Tab.ASK && WindowInsets.ime.getBottom(LocalDensity.current) > 0) Spacer(Modifier.fillMaxWidth().statusBarsPadding())
                else if (short) TopAppBar(
                    title = { CountrySwitch(session.country, Modifier) { c -> runCatching { session.switchCountry(c) }.onFailure { toast(it.message ?: "Could not switch.") } } },
                    actions = {
                        SyncPill(Modifier.padding(end = 8.dp))
                        Ui.actions?.invoke(this)
                        TopChrome(onBell = { bellOpen = true }, onGear = { settingsOpen = true })
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.Background, scrolledContainerColor = Palette.Surface),
                )
                else MediumTopAppBar(
                    title = { FitText(tab.label, tab.short, align = Alignment.CenterStart) },
                    actions = {
                        Ui.actions?.invoke(this)
                        TopChrome(onBell = { bellOpen = true }, onGear = { settingsOpen = true })
                    },
                    scrollBehavior = bar,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.Background, scrolledContainerColor = Palette.Surface),
                )
            }
        },
        snackbarHost = {
            SnackbarHost(snackbar) { d ->
                Snackbar(d, shape = MaterialTheme.shapes.medium, containerColor = Palette.Platinum,
                    contentColor = Palette.OnPlatinum, actionColor = Palette.OnPlatinum)
            }
        },
        bottomBar = {
            if (!short) BoxWithConstraints {
            val words = listOf(Tab.entries.map { it.label.uppercase() }, Tab.entries.map { it.short.uppercase() })
            val style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
            val fit = rememberEqualFit(words, style, maxWidth - 16.dp, 16.dp)
            NavigationBar(containerColor = Palette.Deep, tonalElevation = 0.dp) {
                for (t in Tab.entries) NavigationBarItem(t == tab, { if (t != tab) haptic(HapticFeedbackType.SegmentTick); go(t) },
                    { Icon(t.icon, t.label) },
                    // Material hides the icon from screen readers when a label shows, so the label carries the name.
                    label = { Text(words[fit.form][t.ordinal], style = style.scaled(fit.scale), fontWeight = if (t == tab) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1, softWrap = false,
                        modifier = Modifier.clearAndSetSemantics { contentDescription = t.label }) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = Palette.CardHigh,
                        selectedIconColor = Palette.Platinum, unselectedIconColor = Palette.Muted,
                        selectedTextColor = Palette.Text, unselectedTextColor = Palette.Muted))
            }
            }
        },
        floatingActionButton = {
            AnimatedVisibility((tab == Tab.HOME || tab == Tab.STATS) && !Ui.selecting && !Ui.hideAdd && !Ui.readingDown,
                enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                PopButton(onClick = { haptic(HapticFeedbackType.ContextClick); choosingAdd = true }, shape = MaterialTheme.shapes.large) {
                    Icon(Icons.Rounded.Add, "Add a payment")
                    AnimatedVisibility(!short && !cramped && bar.state.collapsedFraction < 0.5f) { Row { Spacer(Modifier.width(8.dp)); Text("ADD", letterSpacing = 1.5.sp) } }
                }
            }
        },
    ) { padding ->
        Row(Modifier.padding(padding).fillMaxSize().background(Palette.Background)) {
        if (short) SideRail(tab) { if (it != tab) haptic(HapticFeedbackType.SegmentTick); go(it) }
        Column(Modifier.weight(1f).fillMaxHeight()) {
          if (!short) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              CountrySwitch(session.country, Modifier.weight(1f)) { c -> runCatching { session.switchCountry(c) }.onFailure { toast(it.message ?: "Could not switch.") } }
              SyncPill(Modifier.padding(end = 16.dp))
          }
          HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { Tab.entries[it].name }) { page ->
            CompositionLocalProvider(LocalPageActive provides (page == pager.currentPage)) {
                when (Tab.entries[page]) {
                    Tab.HOME -> TransactionsScreen(session.shown, accounts = session.entries, onOpen = { open = it }, onImport = { go(Tab.ACCOUNTS) }, itemized = session.itemized,
                        openings = session.openings, onDelete = { askDelete = it }, onShare = sharePayments, onAdd = { choosingAdd = true },
                        onDuplicate = { askCopy = it }, onCategory = { swapping = it }, onRefresh = refresh, savingsStart = session.savingsStart)
                    Tab.STATS -> StatsScreen(session.entries, session.budgets, session.categories,
                        onSetBudget = { c, p -> runCatching { session.repo?.setBudget(c, p); session.reload() }.onFailure { toast(it.message ?: "") } },
                        gifts = gifts, onOpen = { open = it }, openings = session.openings, parents = session.parents, shown = session.shown,
                        onImport = { session.holdLock(); pickPdfs.launch(arrayOf("application/pdf")) },
                        unsorted = unsorted.sumOf { it.payments.size }, onSort = { sortingOut = true },
                        notice = {
                            TripsLine(session.trips, java.time.LocalDate.now()) { tripsAt = "" }
                            if (backupDue) Nudge(Icons.Rounded.CloudUpload, if (lastBackup == null) "You have no backup yet" else "Your last backup is over a month old", "Back up",
                                onClick = { backingUp = true }) { session.main?.setSetting(BACKUP_LATER, java.time.LocalDate.now().plusDays(14).toString()); putOff++ }
                        },
                        savingsStart = session.savingsStart, onSavingsStart = { p ->
                            runCatching { session.repo!!.setSavingsStart(p); session.reload() }
                                .onSuccess { toast(if (p == 0L) "Starting amount removed." else "Starting amount saved.") }.onFailure { toast(it.message ?: "Could not save.") }
                        })
                    Tab.ACCOUNTS -> AccountsScreen(session.entries, session.imports, results, busy,
                        onPickStatements = { session.holdLock(); pickPdfs.launch(arrayOf("application/pdf")) },
                        onPickCsv = { a -> csvAccount = a; session.holdLock(); pickCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel")) },
                        bills = bills, pending = session.pendingBills,
                        onTakeBill = { openCamera() },
                        onPickBills = { choosePhotos() },
                        onPickBillPdfs = { session.holdLock(); pickBillPdfs.launch(arrayOf("application/pdf")) },
                        onOpen = { open = it }, onOpenBill = { checking = it }, queue = queue, openings = session.openings, layouts = session.layouts,
                        onForgetLayout = { l -> session.repo?.forgetLayout(l.key); session.reload(); toast("Forgotten. The next one will ask again.") },
                        onUndoImport = { r ->
                            runCatching { session.withRepo(r.country!!) { it.removeImport(r.importId!!) } }
                                .onSuccess { gone ->
                                    results = results.filter { it !== r }; queue = queue.filter { it.name != r.name }
                                    session.reload(); toast("Undone: $gone ${if (gone == 1) "payment" else "payments"} removed.")
                                }.onFailure { toast(it.message ?: "Could not undo.") }
                        },
                        onSetBalance = { a, day, held ->
                            runCatching {
                                val o = app.moneytracker.core.Ledger.openingFor(session.entries, session.openings, a, day, held)
                                session.repo!!.opening(o.account, o.date, o.pence); session.reload()
                            }.onSuccess { toast("Amount owed saved.") }.onFailure { toast(it.message ?: "Could not save.") }
                        })
                    Tab.ASK -> AskScreen(session.cloud, padding.calculateBottomPadding(), session::holdLock) { settingsOpen = true }
                }
            }
          }
        }
        }
    }

    BackupSheet(session, backingUp, onClose = { backingUp = false }, onSaved = { putOff++ }, toast)
    if (sortingOut) SortSheet(unsorted, session.shown, session.categories, onDismiss = { sortingOut = false }) { group, category, always ->
        runCatching { session.repo!!.file(group.payments.map { it.id }, category, if (always) group.key else "") }
            .onSuccess { n -> session.reload(); if (n == 1) toast("Saved as $category.") else toast("$n payments saved as $category.") }
            .onFailure { toast(it.message ?: "Could not save.") }
    }
    if (bellOpen) NoticeSheet { bellOpen = false }
    if (askDelete.isNotEmpty()) {
        val ids = askDelete
        val one = session.shown.singleOrNull { it.id == ids.singleOrNull() }
        FormSheet(onDismissRequest = { askDelete = emptyList() },
            title = { Text(if (ids.size == 1) "Delete this payment?" else "Delete ${ids.size} payments?") },
            text = { Text(one?.let { paymentLine(it) } ?: "Only payments added on this phone are deleted. Ones from statements stay.") },
            confirmButton = { TextButton(onClick = { askDelete = emptyList(); deletePayments(ids) }) { Text("Yes, delete", color = Palette.Red) } },
            dismissButton = { TextButton(onClick = { askDelete = emptyList() }) { Text("Cancel") } })
    }
    askCopy?.let { e ->
        FormSheet(onDismissRequest = { askCopy = null }, title = { Text("Copy this payment to today?") }, text = { Text(paymentLine(e)) },
            confirmButton = { PopButton(onClick = { askCopy = null; duplicate(e) }) { Text("Yes, copy") } },
            dismissButton = { TextButton(onClick = { askCopy = null }) { Text("Cancel") } })
    }
    swapping?.let { e ->
        CategorySwapSheet(e, session.categories, onDismiss = { swapping = null }) { c ->
            swapping = null
            runCatching { session.repo!!.setCategory(e.id, c, false) }
                .onSuccess { session.reload(); toast("Saved as $c.") }.onFailure { toast(it.message ?: "Could not save.") }
        }
    }

    layoutAsk?.let { ask ->
        if (ask.found != null) LearnSheet(ask.file, ask.found) { ask.answer.complete(it) }
        else BalancesSheet(ask.file, ask.why) { ask.balances.complete(it) }
    }
    asking?.let { ask ->
        var typed by remember(ask) { mutableStateOf("") }
        FormSheet(onDismissRequest = { ask.answer.complete(null) },
            title = { Text("Statement password") },
            text = {
                Column {
                    Text(if (ask.again) "${ask.file}: that password did not open it. Try again." else "${ask.file} is password-protected.",
                        style = MaterialTheme.typography.bodyMedium)
                    InputField(typed, { typed = it }, singleLine = true, label = { Text("Password") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    Text("Used once, on this phone, to open this file. Only its transactions are kept; the file, this password " +
                        "and the personal details printed on the statement are discarded straight after.",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { PopButton(onClick = { ask.answer.complete(typed.ifEmpty { null }); typed = "" }, enabled = typed.isNotEmpty(), shape = CircleShape) { Text("Open") } },
            dismissButton = { TextButton(onClick = { ask.answer.complete(null); typed = "" }) { Text("Skip this file") } })
    }

    // A category made while choosing one: saved (under its parent, if any), then chosen.
    val newCategory: (String, String?) -> String? = { name, parent ->
        runCatching { session.repo!!.addCategory(name, parent) }
            .onSuccess { session.reload() }.onFailure { toast(it.message ?: "Could not add that category.") }.getOrNull()
    }

    askTrip?.let { (e, trip) ->
        FormSheet(onDismissRequest = { askTrip = null }, title = { Text("Is this part of ${trip.name}?") }, text = { Text(paymentLine(e)) },
            confirmButton = { PopButton(onClick = { askTrip = null; setTrip(listOf(e.id), trip.id) }) { ButtonText("Yes, add it", "Yes") } },
            dismissButton = { TextButton(onClick = { askTrip = null; setTrip(listOf(e.id), "") }) { Text("No") } })
    }
    tripsAt?.takeIf { open == null }?.let { at ->
        TripsSheet(session.trips, at, { tripsAt = it }, { tripsAt = null }, home = session.country,
            lastRate = remember(session.trips) { session.repo?.setting(TRIP_RATE)?.split(' ')?.takeIf { it.size == 2 }?.let { it[0] to it[1] } ?: ("" to "") },
            actions = TripActions(
                onSave = { t -> runCatching { tripsAt = session.repo!!.saveTrip(t); session.reload() }.onFailure { toast(it.message ?: "Could not save.") }.isSuccess },
                onRemove = { id -> session.repo?.removeTrip(id); session.reload(); toast("Trip removed. Its payments stay.") },
                onSet = { ids, trip -> setTrip(ids, trip) },
                onSpend = { t, day, payee, pence, kind, foreign, rate ->
                    runCatching {
                        session.repo!!.addOnTrip(t.id, day, payee, pence, kind, foreign)
                        if (foreign != null) session.repo!!.setSetting(TRIP_RATE, "${foreign.currency} $rate")
                        session.reload()
                    }.onFailure { toast(it.message ?: "Could not save.") }.isSuccess
                },
                onOpen = { e -> open = session.shown.firstOrNull { it.id == e.id } ?: e }))
    }

    open?.let { e ->
        EntrySheet(e, session.categories, onDismiss = { open = null }, trips = session.trips, onTrip = { trip, kind ->
                // The part of the bill a gift card paid goes with it.
                e.gift?.let { setTrip(listOf(it.id), trip, kind.substringBefore(':')) }
                setTrip(listOf(e.id), trip, kind)
            },
            refundOptions = { session.repo?.refundOptions(e.id).orEmpty() },
            onRefund = { refund, payment ->
                runCatching { session.repo!!.setRefund(refund, payment) }
                    .onSuccess { session.reload(); open = session.shown.firstOrNull { it.id == e.id }; toast(if (payment == null) "Not a refund. Both count again." else "Marked as refunded.") }
                    .onFailure { toast(it.message ?: "Could not save.") }
            },
            onCategory = { c, similar ->
                runCatching { session.repo!!.setCategory(e.id, c, similar) }
                    .onSuccess { m ->
                        session.reload(); open = null
                        toast(if (m.keyword.isEmpty()) "Saved as ${m.category}." else "Saved as ${m.category}, with ${m.others} similar payments.")
                    }.onFailure { toast(it.message ?: "Could not save.") }
            },
            onNote = { n -> session.repo?.setNote(e.id, n); session.reload() },
            onDelete = { open = null; askDelete = listOf(e.id) },
            onDate = { d ->
                runCatching { session.repo!!.setDate(e.id, d) }
                    .onSuccess { session.reload(); open = null; toast(it) }
                    .onFailure { toast(it.message ?: "Could not save.") }
            },
            onShop = { shop ->
                runCatching { session.repo!!.setShop(e.id, shop) }
                    .onSuccess { session.reload(); open = null; toast(it) }
                    .onFailure { toast(it.message ?: "Could not save.") }
            },
            onPaidByGift = { gift ->
                runCatching { if (gift) session.repo!!.paidByGiftCard(e.id) else session.repo!!.notByGiftCard(e.id, cash = false) }
                    .onSuccess { session.reload(); open = null; toast(if (gift) "Counted as paid by gift card." else "Waits for your bank statement again.") }
                    .onFailure { toast(it.message ?: "Could not save.") }
            },
            items = remember(e.id, session.itemized) { session.repo?.itemsOf(e.id).orEmpty() },
            onRemoveItems = { session.repo?.editItems(e.id, emptyList()); session.reload(); open = null; toast("Items removed.") },
            onSaveItems = { list -> session.repo?.editItems(e.id, list); session.reload(); open = null; toast("Items saved.") },
            parents = session.parents, onNewCategory = newCategory,
            onGift = { gift ->
                runCatching { session.repo!!.markGift(e.id, gift) }
                    // Kept open when switched on, to say what the card is worth.
                    .onSuccess { c -> session.reload(); open = if (gift) session.entries.firstOrNull { it.id == e.id } else null
                        toast(if (gift) "Now under Stats, Gift cards." else "Not a gift card. Saved as $c.") }
                    .onFailure { toast(it.message ?: "Could not save.") }
            },
            giftValue = remember(e) { session.repo?.takeIf { e.category == app.moneytracker.core.Categories.GIFT_CARDS }?.giftValue(e.id) },
            onGiftValue = { face ->
                runCatching { session.repo!!.setGiftValue(e.id, face) }
                    .onSuccess { session.reload(); open = null; toast("Saved.") }
                    .onFailure { toast(it.message ?: "Could not save.") }
            })
    }

    checking?.let { bill ->
        BillSheet(bill, { date, due -> session.repo?.candidatesFor(date, due).orEmpty() }, onDismiss = { checking = null },
            onAdd = { checked ->
                runCatching { session.repo!!.addChecked(bill.id, checked) }
                    .onSuccess { r ->
                        session.reload()
                        checking = session.pendingBills.firstOrNull { it.id == r.waiting }
                        toast(r.note)
                    }.onFailure { toast(it.message ?: "Could not save.") }
            },
            onSave = { payment, checked ->
                session.repo?.attachBill(bill.id, payment, checked.items, checked); session.reload(); checking = null; toast("Bill saved to that payment.")
            },
            onDelete = { session.repo?.dropBill(bill.id); session.reload(); checking = null; toast("Bill deleted.") })
    }

    if (choosingAdd) AddSheet(busy, { choosingAdd = false }, onTake = { choosingAdd = false; openCamera() },
        onPick = { choosingAdd = false; choosePhotos() }, onType = { choosingAdd = false; adding = true })

    AnimatedVisibility(adding, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        BackHandler { adding = false }
        AddScreen(session.categories, accountsFor(session.country, session.entries), onClose = { adding = false },
            parents = session.parents, onNewCategory = newCategory,
            payees = remember(session.entries) { recentPayees(session.entries).map { it.first } },
            usual = remember(session.entries) { recentPayees(session.entries).toMap() }) { date, account, payee, pence, category, note ->
            runCatching { session.repo!!.addManual(date, account, payee, pence, category, note) }
                .onSuccess { id ->
                    session.reload(); adding = false
                    // Asked, never assumed: something paid at home in those days may have nothing to do with it.
                    if (pence < 0 && category !in app.moneytracker.core.Categories.NOT_SPENDING) session.trips.firstOrNull { date in it.trip }
                        ?.let { t -> session.entries.firstOrNull { it.id == id }?.let { askTrip = it to t.trip } }
                    // A reminder when this payment takes its category over budget for that month.
                    val month = java.time.YearMonth.from(date)
                    val over = app.moneytracker.core.Ledger.budgetUse(session.entries, month, session.budgets, session.parents)
                        .firstOrNull { it.category == category && it.over }
                    toast(if (over == null) "Saved." else "Saved. $category is now over budget by "
                        + app.moneytracker.core.Money.format(over.spent - over.budget) + ".")
                    if (over != null) Notices.post(Icons.Rounded.Warning, "$category is over budget",
                        "Over by " + app.moneytracker.core.Money.format(over.spent - over.budget) + " this month.")
                }
                .onFailure { toast(it.message ?: "Could not save.") }
        }
    }
}

/** UK or India: each country's money is kept apart, in its own currency. */
@Composable
private fun CountrySwitch(country: Country, modifier: Modifier = Modifier, onChoose: (Country) -> Unit) {
    ChoiceChips(Country.entries, country, listOf({ if (it == Country.UK) "UK · £" else "India · ₹" }, { if (it == Country.UK) "UK" else "India" },
        { if (it == Country.UK) "£" else "₹" }), onChoose, modifier.padding(horizontal = if (isShort()) 0.dp else 16.dp, vertical = 6.dp),
        MaterialTheme.typography.labelLarge)
}

/** The pages down the side, for a phone held sideways. */
@Composable
private fun SideRail(tab: Tab, onGo: (Tab) -> Unit) {
    val words = listOf(Tab.entries.map { it.label.uppercase() }, Tab.entries.map { it.short.uppercase() })
    val style = MaterialTheme.typography.labelSmall
    // The names stand one above the other, so each has the rail's whole width.
    val fit = rememberEqualFit(words, style, 80.dp * Tab.entries.size, 6.dp)
    NavigationRail(containerColor = Palette.Deep, windowInsets = WindowInsets(0)) {
        for (t in Tab.entries) NavigationRailItem(t == tab, { onGo(t) }, { Icon(t.icon, t.label) },
            label = { Text(words[fit.form][t.ordinal], style = style.scaled(fit.scale), maxLines = 1, softWrap = false,
                modifier = Modifier.clearAndSetSemantics { contentDescription = t.label }) },
            colors = NavigationRailItemDefaults.colors(indicatorColor = Palette.CardHigh,
                selectedIconColor = Palette.Platinum, unselectedIconColor = Palette.Muted,
                selectedTextColor = Palette.Text, unselectedTextColor = Palette.Muted))
    }
}

/** Payees newest first, each with the category its latest payment went in. */
private fun recentPayees(entries: List<Entry>): List<Pair<String, String>> =
    entries.asSequence().filter { it.typedIn || it.pence < 0 }.sortedByDescending { it.date }
        .map { it.description.trim() to it.category }.filter { it.first.length in 2..40 }
        .distinctBy { it.first }.toList()

/** One payment in words, for a question about it: "Market stall · £12.50 · 3 Dec 2026". */
private fun paymentLine(e: Entry) = listOf(e.note.ifBlank { e.description }.ifBlank { e.category }, app.moneytracker.core.Money.format(kotlin.math.abs(e.pence)),
    e.date.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy", java.util.Locale.UK))).joinToString(" · ")
