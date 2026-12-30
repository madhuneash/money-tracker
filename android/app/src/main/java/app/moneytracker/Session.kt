package app.moneytracker

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.moneytracker.core.Quick
import app.moneytracker.core.Trips
import app.moneytracker.core.GiftCards
import app.moneytracker.core.Backup
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
import app.moneytracker.data.Cloud
import app.moneytracker.data.Repository
import app.moneytracker.security.Vault
import app.moneytracker.ui.Look

/**
 * What is unlocked right now. The database is open only between unlocking and locking; locking closes
 * it and drops everything held in memory. The app locks after a minute in the background.
 */
class Session(private val app: Application) : DefaultLifecycleObserver {
    val vault = Vault(app)
    /** A cloud model with your own key, if you turned one on, and the Ask tab's conversation. */
    val cloud = Cloud(this)

    /** The data on screen: the chosen country's database. */
    var repo by mutableStateOf<Repository?>(null)
        private set
    /** The UK database, open while unlocked. It also holds the app's settings, such as the laptop pairing. */
    var main by mutableStateOf<Repository?>(null)
        private set
    /** Each country's money is separate; this is the one on screen. */
    var country by mutableStateOf(Country.UK)
        private set
    var entries by mutableStateOf<List<Entry>>(emptyList())
    /** The payments as listed on screen: a bill paid part by gift card is one. Balances use [entries]. */
    var shown by mutableStateOf<List<Entry>>(emptyList())
        private set
    var categories by mutableStateOf<List<String>>(emptyList())
        private set
    /** Each subcategory and the category it is under. */
    var parents by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var budgets by mutableStateOf<List<app.moneytracker.core.Budget>>(emptyList())
        private set
    var rules by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var imports by mutableStateOf<List<Repository.Import>>(emptyList())
        private set
    /** Files shared from another app, until they are looked at. They wait here while the app is locked. */
    var shared by mutableStateOf<app.moneytracker.data.Shared?>(null)
    /** Those among them that need a question: what they are, or whose account a CSV is from. */
    var sharedToAsk by mutableStateOf<List<app.moneytracker.data.Shared>>(emptyList())
    /** Kinds of statement learned. */
    var layouts by mutableStateOf<List<Repository.Layout>>(emptyList())
        private set
    /** Each account's balance before its earliest statement that prints one. */
    /** Savings from before the first statement; 0 unless you added it. */
    var trips by mutableStateOf<List<app.moneytracker.core.TripView>>(emptyList())
        private set
    var savingsStart by mutableStateOf(0L)
    var openings by mutableStateOf<List<app.moneytracker.core.Opening>>(emptyList())
        private set
    /** Bills read from photos that still need a payment. */
    var pendingBills by mutableStateOf<List<Repository.Pending>>(emptyList())
        private set
    /** Payments that have items from a bill. */
    var itemized by mutableStateOf<Set<String>>(emptySet())
        private set

    /** Kept only while unlocked, for changing the PIN or adding a fingerprint. Zeroed on lock. */
    private var key: ByteArray? = null
    private var backgroundAt = 0L
    /** While the camera or a file picker is open, the app may stay unlocked a little longer. */
    private var holdUntil = 0L

    /** The photo the camera app is taking; kept here because turning the phone meanwhile makes the screen afresh. */
    var shot: Pair<java.io.File, android.net.Uri>? = null

    /** Called before handing over to the camera or a picker: up to 5 minutes away without locking. */
    fun holdLock() {
        holdUntil = SystemClock.elapsedRealtime() + HOLD_MS
    }

    val unlocked: Boolean get() = repo != null

    fun open(dbKey: ByteArray) {
        main = Repository.open(app, dbKey)
        // Bills waiting from earlier versions become payments; any whose statement is in are matched.
        runCatching { main?.retryBills() }
        key = dbKey
        cloud.open()
        show(Country.of(main?.setting(COUNTRY)))
    }

    /** Shows another country's money, and remembers the choice. */
    fun switchCountry(to: Country) {
        if (to == country && repo != null) return
        main?.setSetting(COUNTRY, to.code)
        cloud.stop() // the other country's money is another conversation
        show(to)
    }

    private fun show(to: Country) {
        val k = key ?: return
        if (repo != null && repo !== main) repo?.close()
        repo = if (to == Country.UK) main else Repository.open(app, k, to).also { runCatching { it.retryBills() } }
        country = to
        Money.country = to
        reload()
        cloud.resume()
    }

    /**
     * A country's data for one job, such as a statement from the other country's bank or syncing: the
     * one already open if it is, otherwise opened for the job and closed after.
     */
    fun <T> withRepo(of: Country, use: (Repository) -> T): T {
        val open = when (of) { country -> repo; Country.UK -> main; else -> null }
        if (open != null) return use(open)
        val r = Repository.open(app, requireNotNull(key) { "Locked." }, of)
        try { return use(r) } finally { r.close() }
    }

    /** The countries that have data, the UK always (it holds the settings). */
    fun countriesInUse(): List<Country> = Country.entries.filter { it == Country.UK || it == country || Repository.exists(app, it) }

    fun <T> withKey(use: (ByteArray) -> T): T = use(requireNotNull(key) { "Locked." })

    fun reload() {
        val r = repo ?: return
        entries = r.marked()
        categories = r.categories()
        parents = r.parents()
        budgets = r.budgetList()
        rules = r.rules()
        imports = r.imports()
        layouts = r.layouts()
        openings = r.openings()
        savingsStart = r.savingsStart()
        pendingBills = r.pendingBills()
        itemized = r.withItems()
        shown = GiftCards.join(entries, r.giftParts())
        trips = r.trips().let { list ->
            if (list.isEmpty()) emptyList() else Quick.regularPayees(entries).let { regular ->
                Trips.views(list, entries, r.tripChoices(), r.foreignAmounts(), country) { Quick.payeeKey(it.description) in regular }
            }
        }
    }

    fun lock() {
        cloud.close()
        if (repo !== main) repo?.close()
        main?.close()
        repo = null
        main = null
        key?.fill(0)
        key = null
        layouts = emptyList()
        trips = emptyList()
        savingsStart = 0
        entries = emptyList(); shown = emptyList(); categories = emptyList(); parents = emptyMap(); budgets = emptyList(); rules = emptyMap(); imports = emptyList(); pendingBills = emptyList(); itemized = emptySet()
    }

    /** Everything here, for a backup: each country's data, the key that opens it, and how the app looks. */
    fun backup(context: android.content.Context) = Backup.Contents(System.currentTimeMillis(), Repository.version, withKey { it.copyOf() },
        countriesInUse().associate { c -> c.code to withRepo(c) { it.copy(context) } }, Look.saved(context))

    /** On a phone with nothing set up yet: puts a backup in place behind a new [pin], and opens it. */
    fun restore(from: Backup.Contents, pin: CharArray) {
        check(!vault.isSetUp) { "This phone already has data." }
        if (from.databaseVersion > Repository.version) throw IllegalStateException("This backup is from a newer version of the app. Update the app, then try again.")
        requireNotNull(from.databases[Country.UK.code]) { "This backup has no data in it." }
        Repository.delete(app)
        for ((code, bytes) in from.databases) Repository.restore(app, Country.of(code), bytes)
        open(vault.create(pin, from.key))
        Look.restore(app, from.look)
    }

    /** Clears a setup that failed, or data that can no longer be opened: the database files and every key. */
    fun eraseAll() {
        lock()
        Repository.delete(app)
        vault.destroy()
    }

    override fun onStop(owner: LifecycleOwner) {
        backgroundAt = SystemClock.elapsedRealtime()
    }

    override fun onStart(owner: LifecycleOwner) {
        val now = SystemClock.elapsedRealtime()
        val held = now < holdUntil
        holdUntil = 0
        if (unlocked && !held && now - backgroundAt > LOCK_AFTER_MS) lock()
    }

    private companion object {
        const val LOCK_AFTER_MS = 60_000L
        const val HOLD_MS = 5 * 60_000L
        const val COUNTRY = "country"
    }
}
