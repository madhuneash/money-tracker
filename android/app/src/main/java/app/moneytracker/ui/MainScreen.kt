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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import app.moneytracker.data.Importer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A locked statement waiting for its password: [answer] gets the password, or null to skip the file. */
private class PasswordAsk(val file: String, val again: Boolean, val answer: CompletableDeferred<String?> = CompletableDeferred())

private enum class Tab(val icon: ImageVector, val label: String) {
    // Opens on the chart; the day-by-day list is next.
    STATS(Icons.Rounded.BarChart, "Stats"), HOME(Icons.Rounded.ReceiptLong, "Transactions"),
    ACCOUNTS(Icons.Rounded.Storage, "Accounts"), SETTINGS(Icons.Rounded.Settings, "Settings")
}

@Composable
fun MainScreen(session: Session, gifts: @Composable () -> Unit, laptop: @Composable () -> Unit,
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
    var asking by remember { mutableStateOf<PasswordAsk?>(null) }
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
        if (session.repo == null || uris.isEmpty()) return
        scope.launch {
            busy = true
            val done = mutableListOf<Importer.Result>()
            for (uri in uris) {
                var password: String? = null
                var r = withContext(Dispatchers.IO) { importer.import(session, uri, csvAccount) }
                // A locked statement: ask for its password and read it again, as often as it is wrong.
                while (r.needsPassword) {
                    val ask = PasswordAsk(r.name, again = password != null)
                    asking = ask
                    password = ask.answer.await()
                    asking = null
                    if (password == null) { r = r.copy(error = "Skipped: no password given.", needsPassword = false); break }
                    val tried = password
                    r = withContext(Dispatchers.IO) { importer.import(session, uri, csvAccount, tried) }
                }
                password = null
                done += r
            }
            results = done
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

    val bar = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val haptic = rememberHaptic()
    SideEffect { Ui.snack = snackbar; Ui.scope = scope }
    // A new tab starts with its large title and nothing picked.
    LaunchedEffect(tab) { Ui.clearSelection(); bar.state.heightOffset = 0f; bar.state.contentOffset = 0f }
    // Back first ends a selection, then returns to Stats, then leaves.
    BackHandler(Ui.selecting) { Ui.clearSelection() }
    BackHandler(tab != Tab.STATS && !Ui.selecting) { tab = Tab.STATS }

    // Payments typed in on this phone can be deleted, with Undo; ones from statements stay.
    val deletePayments: (List<String>) -> Unit = { ids ->
        val mine = session.entries.filter { it.id in ids && it.typedIn }.map { it.id }
        val kept = ids.size - mine.size
        if (mine.isEmpty()) toast("Payments from statements can't be deleted; only ones added on this phone.")
        else Ui.undoable(mine, (if (mine.size == 1) "Payment deleted" else "${mine.size} payments deleted") +
            (if (kept > 0) " ($kept from statements kept)" else "")) {
            mine.forEach { session.repo?.deleteManual(it) }; session.reload()
        }
    }
    val sharePayments: (List<String>) -> Unit = { ids ->
        val list = session.entries.filter { it.id in ids }.sortedBy { it.date }
        session.holdLock()
        shareText(context, if (list.size == 1) "1 payment" else "${list.size} payments",
            list.map { "${it.date} · ${it.note.ifBlank { it.description }} · ${app.moneytracker.core.Money.format(it.pence, true)}" })
    }

    Scaffold(
        modifier = Modifier.nestedScroll(bar.nestedScrollConnection),
        containerColor = Palette.Background,
        topBar = {
            AnimatedContent(Ui.selecting, transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) }, label = "bar") { picking ->
                if (picking) TopAppBar(
                    title = { Text("${Ui.selected.size} selected") },
                    navigationIcon = { IconButton({ Ui.clearSelection() }) { Icon(Icons.Rounded.Close, "Stop selecting") } },
                    actions = {
                        TextButton({ haptic(HapticFeedbackType.SegmentTick); Ui.selectAll() }) { Text("All") }
                        for (act in Ui.bulk) TextButton({ haptic(HapticFeedbackType.Confirm); val ids = Ui.selected.toList(); Ui.clearSelection(); act.run(ids) }) {
                            Icon(act.icon, null, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(act.label)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        titleContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        navigationIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        actionIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                )
                else MediumTopAppBar(
                    title = { Text(tab.label) },
                    actions = { Ui.actions?.invoke(this) },
                    scrollBehavior = bar,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Palette.Background,
                        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer),
                )
            }
        },
        snackbarHost = {
            SnackbarHost(snackbar) { d ->
                Snackbar(d, shape = MaterialTheme.shapes.medium, containerColor = MaterialTheme.colorScheme.inverseSurface,
                    contentColor = MaterialTheme.colorScheme.inverseOnSurface, actionColor = MaterialTheme.colorScheme.inversePrimary)
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (t in Tab.entries) NavigationBarItem(t == tab, { if (t != tab) haptic(HapticFeedbackType.SegmentTick); tab = t },
                    { Icon(t.icon, t.label) },
                    // Material hides the icon from screen readers when a label shows, so the label carries the name.
                    label = { Text(t.label, fontWeight = if (t == tab) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.clearAndSetSemantics { contentDescription = t.label }) },
                    colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer, unselectedIconColor = Palette.Muted,
                        selectedTextColor = MaterialTheme.colorScheme.onSurface, unselectedTextColor = Palette.Muted))
            }
        },
        floatingActionButton = {
            AnimatedVisibility((tab == Tab.HOME || tab == Tab.STATS) && !Ui.selecting,
                enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                ExtendedFloatingActionButton(
                    text = { Text("Add") }, icon = { Icon(Icons.Rounded.Add, "Add a payment") },
                    onClick = { haptic(HapticFeedbackType.ContextClick); adding = true },
                    expanded = bar.state.collapsedFraction < 0.5f,
                    containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().background(Palette.Background)) {
          CountrySwitch(session.country) { c -> runCatching { session.switchCountry(c) }.onFailure { toast(it.message ?: "Could not switch.") } }
          Box(Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(tab, transitionSpec = {
                (fadeIn(tween(220)) + slideInVertically(spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow)) { it / 24 }) togetherWith fadeOut(tween(90))
            }, label = "tab") { t ->
                when (t) {
                    Tab.HOME -> TransactionsScreen(session.entries, onOpen = { open = it }, onImport = { tab = Tab.ACCOUNTS }, itemized = session.itemized,
                        openings = session.openings, onDelete = deletePayments, onShare = sharePayments, onAdd = { adding = true })
                    Tab.STATS -> StatsScreen(session.entries, session.budgets, session.categories,
                        onSetBudget = { c, p -> runCatching { session.repo?.setBudget(c, p); session.reload() }.onFailure { toast(it.message ?: "") } },
                        gifts = gifts, onOpen = { open = it }, openings = session.openings, parents = session.parents)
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
            confirmButton = { Button(onClick = { ask.answer.complete(typed.ifEmpty { null }); typed = "" }, enabled = typed.isNotEmpty(), shape = CircleShape) { Text("Open") } },
            dismissButton = { TextButton(onClick = { ask.answer.complete(null); typed = "" }) { Text("Skip this file") } })
    }

    // A category made while choosing one: saved (under its parent, if any), then chosen.
    val newCategory: (String, String?) -> String? = { name, parent ->
        runCatching { session.repo!!.addCategory(name, parent) }
            .onSuccess { session.reload() }.onFailure { toast(it.message ?: "Could not add that category.") }.getOrNull()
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
            onRemoveItems = { session.repo?.editItems(e.id, emptyList()); session.reload(); open = null; toast("Items removed.") },
            onSaveItems = { list -> session.repo?.editItems(e.id, list); session.reload(); open = null; toast("Items saved.") },
            parents = session.parents, onNewCategory = newCategory)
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
        AddScreen(session.categories, accountsFor(session.country), onClose = { adding = false },
            parents = session.parents, onNewCategory = newCategory,
            payees = remember(session.entries) { session.entries.filter { it.typedIn || it.pence < 0 }.map { it.description.trim() }.filter { it.length in 2..40 }.distinct() }) { date, account, payee, pence, category, note ->
            runCatching { session.repo!!.addManual(date, account, payee, pence, category, note) }
                .onSuccess {
                    session.reload(); adding = false
                    // A reminder when this payment takes its category over budget for that month.
                    val month = java.time.YearMonth.from(date)
                    val over = app.moneytracker.core.Ledger.budgetUse(session.entries, month, session.budgets, session.parents)
                        .firstOrNull { it.category == category && it.over }
                    toast(if (over == null) "Saved." else "Saved. $category is now over budget by "
                        + app.moneytracker.core.Money.format(over.spent - over.budget) + ".")
                }
                .onFailure { toast(it.message ?: "Could not save.") }
        }
    }
}

/** UK or India: each country's money is kept apart, in its own currency. */
@Composable
private fun CountrySwitch(country: Country, onChoose: (Country) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in Country.entries) FilterChip(selected = c == country, onClick = { onChoose(c) },
            label = { Text(if (c == Country.UK) "UK · £" else "India · ₹") })
    }
}
