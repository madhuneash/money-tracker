package app.moneytracker.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.Entry
import app.moneytracker.data.Importer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val icon: ImageVector, val label: String) {
    // Opens on the chart; the day-by-day list is next.
    STATS(Icons.Rounded.BarChart, "Stats"), HOME(Icons.Rounded.ReceiptLong, "Transactions"),
    ACCOUNTS(Icons.Rounded.Storage, "Accounts"), SETTINGS(Icons.Rounded.Settings, "Settings")
}

@Composable
fun MainScreen(session: Session, ask: @Composable () -> Unit, laptop: @Composable () -> Unit,
               autoSync: suspend () -> String? = { null }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val toast: (String) -> Unit = { m -> scope.launch { snackbar.showSnackbar(m) } }
    // Each unlock: sync with the laptop if it can be reached; nothing is said when it cannot.
    LaunchedEffect(Unit) { autoSync()?.let(toast) }
    var tab by rememberSaveable { mutableStateOf(Tab.STATS) }
    var adding by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf<Entry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Importer.Result>>(emptyList()) }
    val importer = remember { Importer(context) }
    val billReader = remember { app.moneytracker.data.BillReader(context) }
    var bills by remember { mutableStateOf<List<BillOutcome>>(emptyList()) }
    var checking by remember { mutableStateOf<app.moneytracker.data.Repository.Pending?>(null) }

    // Photos are read one at a time, in memory only; the picker gives no lasting access to them.
    // [afterRead] runs once reading is over, whatever happened: it wipes a photo taken with the camera.
    fun readBills(uris: List<Uri>, afterRead: () -> Unit = {}) {
        val repo = session.repo ?: return afterRead()
        if (uris.isEmpty()) return afterRead()
        scope.launch {
            busy = true
            bills = withContext(Dispatchers.IO) {
                try { uris.mapIndexed { n, uri ->
                    try {
                        val draft = billReader.read(uri)
                        val r = repo.saveBill(draft)
                        val title = listOf(draft.shop.ifBlank { "Bill ${n + 1}" }, draft.date, if (draft.total > 0) app.moneytracker.core.Money.format(draft.total) else "")
                            .filter { it.isNotBlank() }.joinToString(" · ")
                        BillOutcome(title, r.status, r.note)
                    } catch (e: Exception) {
                        BillOutcome("Photo ${n + 1}", "error", e.message ?: "This photo could not be read.")
                    }
                } } finally { afterRead() }
            }
            session.reload()
            busy = false
            val saved = bills.count { it.status == "saved" }
            val waiting = bills.count { it.status == "review" }
            toast(listOfNotNull(saved.takeIf { it > 0 }?.let { if (it == 1) "1 bill saved" else "$it bills saved" }, waiting.takeIf { it > 0 }?.let { "$it to check" })
                .joinToString(", ").ifEmpty { "No bills saved." })
        }
    }
    val pickBills = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { readBills(it) }

    // The camera app writes one photo into the private cache; it is read, then overwritten and deleted.
    var shot by remember { mutableStateOf<Pair<java.io.File, Uri>?>(null) }
    val takeBill = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val (file, uri) = shot ?: return@rememberLauncherForActivityResult
        shot = null
        if (taken && file.length() > 0) readBills(listOf(uri)) { app.moneytracker.data.Capture.wipe(file) }
        else app.moneytracker.data.Capture.wipe(file)
    }
    fun openCamera() {
        val photo = app.moneytracker.data.Capture.newPhoto(context)
        shot = photo
        session.holdLock()
        try {
            takeBill.launch(photo.second)
        } catch (e: android.content.ActivityNotFoundException) {
            app.moneytracker.data.Capture.wipe(photo.first)
            shot = null
            toast("No camera app was found. Take a photo with your camera, then use Bill photos.")
        }
    }

    fun importAll(uris: List<Uri>, csvAccount: String?) {
        val repo = session.repo ?: return
        if (uris.isEmpty()) return
        scope.launch {
            busy = true
            results = withContext(Dispatchers.IO) { uris.map { importer.import(repo, it, csvAccount) } }
            session.reload()
            busy = false
            val added = results.sumOf { it.added }
            toast(if (results.any { it.error != null }) "Some files could not be imported." else "Added $added new transactions.")
        }
    }
    // Android's own picker: the app gets one-time access to the chosen files only.
    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { importAll(it, null) }
    var csvAccount by remember { mutableStateOf<String?>(null) }
    val pickCsv = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { importAll(listOf(it), csvAccount) } }

    BackHandler(tab != Tab.STATS) { tab = Tab.STATS }

    Scaffold(
        containerColor = Palette.Background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = Palette.Surface, tonalElevation = 0.dp) {
                for (t in Tab.entries) NavigationBarItem(t == tab, { tab = t }, { Icon(t.icon, t.label) },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = Palette.AccentLight, indicatorColor = Palette.CardHigh,
                        unselectedIconColor = Palette.Muted))
            }
        },
        floatingActionButton = {
            AnimatedVisibility(tab == Tab.HOME || tab == Tab.STATS, enter = scaleIn(), exit = scaleOut()) {
                FloatingActionButton(onClick = { adding = true }, shape = CircleShape, containerColor = Palette.Accent) {
                    Icon(Icons.Rounded.Add, "Add a payment")
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(Palette.Background)) {
            AnimatedContent(tab, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "tab") { t ->
                when (t) {
                    Tab.HOME -> TransactionsScreen(session.entries, onOpen = { open = it }, onImport = { tab = Tab.ACCOUNTS }, itemized = session.itemized)
                    Tab.STATS -> StatsScreen(session.entries, session.budgets, session.categories,
                        onSetBudget = { c, p -> runCatching { session.repo?.setBudget(c, p); session.reload() }.onFailure { toast(it.message ?: "") } },
                        ask = ask, onOpen = { open = it })
                    Tab.ACCOUNTS -> AccountsScreen(session.entries, session.imports, results, busy,
                        onPickStatements = { session.holdLock(); pickPdfs.launch(arrayOf("application/pdf")) },
                        onPickCsv = { a -> csvAccount = a; session.holdLock(); pickCsv.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/vnd.ms-excel")) },
                        bills = bills, pending = session.pendingBills,
                        onTakeBill = { openCamera() },
                        onPickBills = { session.holdLock(); pickBills.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onOpenBill = { checking = it })
                    Tab.SETTINGS -> SettingsScreen(session, laptop, toast)
                }
            }
        }
    }

    open?.let { e ->
        EntrySheet(e, session.categories, onDismiss = { open = null },
            onCategory = { c, similar ->
                runCatching { session.repo!!.setCategory(e.id, c, similar) }
                    .onSuccess { m ->
                        session.reload(); open = null
                        toast(if (m.keyword.isEmpty()) "Saved as ${m.category}." else "Saved as ${m.category}, with ${m.others} similar payments.")
                    }.onFailure { toast(it.message ?: "Could not save.") }
            },
            onNote = { n -> session.repo?.setNote(e.id, n); session.reload() },
            onDelete = { session.repo?.deleteManual(e.id); session.reload(); open = null; toast("Deleted.") },
            items = remember(e.id, session.itemized) { session.repo?.itemsOf(e.id).orEmpty() },
            onRemoveItems = { session.repo?.setItems(e.id, emptyList()); session.reload(); open = null; toast("Items removed.") })
    }

    checking?.let { bill ->
        val candidates = remember(bill.id) { session.repo?.candidatesFor(bill.draft.date, bill.draft.total).orEmpty() }
        BillSheet(bill, candidates, onDismiss = { checking = null },
            onSave = { payment, items ->
                session.repo?.attachBill(bill.id, payment, items); session.reload(); checking = null; toast("Bill saved to that payment.")
            },
            onDelete = { session.repo?.dropBill(bill.id); session.reload(); checking = null; toast("Bill deleted.") })
    }

    AnimatedVisibility(adding, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        BackHandler { adding = false }
        AddScreen(session.categories, ACCOUNTS, onClose = { adding = false }) { date, account, payee, pence, category, note ->
            runCatching { session.repo!!.addManual(date, account, payee, pence, category, note) }
                .onSuccess {
                    session.reload(); adding = false
                    // A reminder when this payment takes its category over budget for that month.
                    val month = java.time.YearMonth.from(date)
                    val over = app.moneytracker.core.Ledger.budgetUse(session.entries, month, session.budgets)
                        .firstOrNull { it.category == category && it.over }
                    toast(if (over == null) "Saved." else "Saved. $category is now over budget by "
                        + app.moneytracker.core.Money.format(over.spent - over.budget) + ".")
                }
                .onFailure { toast(it.message ?: "Could not save.") }
        }
    }
}
