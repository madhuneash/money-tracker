package app.moneytracker

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.moneytracker.core.Entry
import app.moneytracker.data.Repository
import app.moneytracker.security.Vault

/**
 * What is unlocked right now. The database is open only between unlocking and locking; locking closes
 * it and drops everything held in memory. The app locks after a minute in the background.
 */
class Session(private val app: Application) : DefaultLifecycleObserver {
    val vault = Vault(app)

    var repo by mutableStateOf<Repository?>(null)
        private set
    var entries by mutableStateOf<List<Entry>>(emptyList())
        private set
    var categories by mutableStateOf<List<String>>(emptyList())
        private set
    var budgets by mutableStateOf<List<app.moneytracker.core.Budget>>(emptyList())
        private set
    var rules by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var imports by mutableStateOf<List<Repository.Import>>(emptyList())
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

    /** Called before handing over to the camera or a picker: up to 5 minutes away without locking. */
    fun holdLock() {
        holdUntil = SystemClock.elapsedRealtime() + HOLD_MS
    }

    val unlocked: Boolean get() = repo != null

    fun open(dbKey: ByteArray) {
        repo = Repository.open(app, dbKey)
        // Bills waiting from earlier versions become payments; any whose statement is in are matched.
        runCatching { repo?.retryBills() }
        key = dbKey
        reload()
    }

    fun <T> withKey(use: (ByteArray) -> T): T = use(requireNotNull(key) { "Locked." })

    fun reload() {
        val r = repo ?: return
        entries = r.entries()
        categories = r.categories()
        budgets = r.budgetList()
        rules = r.rules()
        imports = r.imports()
        pendingBills = r.pendingBills()
        itemized = r.withItems()
    }

    fun lock() {
        repo?.close()
        repo = null
        key?.fill(0)
        key = null
        entries = emptyList(); categories = emptyList(); budgets = emptyList(); rules = emptyMap(); imports = emptyList(); pendingBills = emptyList(); itemized = emptySet()
    }

    /** Erases everything: the database file and every key. */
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
    }
}
