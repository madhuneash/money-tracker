package app.moneytracker.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.moneytracker.BuildConfig
import app.moneytracker.Session
import app.moneytracker.core.*
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.YearMonth

/**
 * The cloud model you may turn on for this phone, and the conversation on the Ask tab. All of it is forgotten when the
 * app locks, except your choice and key, which stay sealed (Vault.keepSecret). Statements have no way here.
 */
class Cloud(private val session: Session) {
    /** Null until a key is saved. */
    var choice by mutableStateOf<CloudChoice?>(null)
        private set
    val talk = mutableStateListOf<Said>()
    var asking by mutableStateOf(false)
        private set
    private var job: Job? = null
    /** The question being answered now: one that was stopped may look nothing more up, and change nothing. */
    @Volatile private var current: Any? = null

    /** The connection; only a test build can put another in its place. */
    var post: Post = Https::post
        set(value) { check(BuildConfig.DEBUG); field = value }

    fun open() {
        val m = session.withKey { session.vault.secret(NAME, it) }?.let { runCatching { Json.parse(it) }.getOrNull() } as? Map<*, *>
        val provider = Provider.of(m?.get("provider"))
        choice = if (m == null || provider == null) null
            else CloudChoice(provider, m["key"].toString(), m["model"].toString(), m["bills"] == true, m["questions"] == true)
    }

    fun close() { stop(); talk.clear(); choice = null }

    fun save(c: CloudChoice?) {
        val text = c?.let { Json.write(mapOf("provider" to it.provider.code, "key" to it.key, "model" to it.model, "bills" to it.bills, "questions" to it.questions)) }
        session.withKey { session.vault.keepSecret(NAME, text, it) }
        choice = c
    }

    /** The models a new key may use; the key is kept only once one is chosen. Not on the main thread. */
    fun models(provider: Provider, key: String): List<String> {
        require(CloudModel.looksLikeKey(key)) { "That does not look like a key." }
        return CloudModel(CloudChoice(provider, key), post).models()
    }

    fun clear() { stop(); talk.clear() }

    fun stop() { job?.cancel(); job = null; current = null; asking = false }

    fun ask(question: String) {
        val c = choice?.takeIf { it.questions } ?: return
        val words = question.trim().take(500)
        if (words.isEmpty() || asking) return
        talk += Said(true, words)
        asking = true
        val books = books()
        val before = talk.toList()
        job = MainScope().launch {
            val (said, tokens) = try {
                withContext(Dispatchers.IO) { Ask.answer(CloudModel(c, post), books, before) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Said(false, "Something went wrong. Try again.", trouble = true) to 0L
            }
            if (!isActive || !session.unlocked) return@launch
            count("questions", tokens)
            if (said.changed.isNotEmpty()) session.reload()
            talk += said
            asking = false
        }
    }

    private fun books(): Books {
        val r = session.repo!!
        val country = session.country
        val mine = Any().also { current = it }
        fun <T> now(use: (Repository) -> T): T { require(current === mine) { "Stopped." }; return session.withRepo(country, use) }
        return Books(country, LocalDate.now(), session.entries, session.shown, session.categories, session.parents, { now { it.budgetList() } },
            session.trips, session.savingsStart, { id -> now { it.itemsOf(id) } }, r.withItems(), object : BudgetChanges {
                override fun add(category: String, pence: Long, recurring: Boolean, start: YearMonth) = now { it.budgetChanges.add(category, pence, recurring, start) }
                override fun update(category: String, pence: Long) = now { it.budgetChanges.update(category, pence) }
                override fun extend(category: String, months: Int) = now { it.budgetChanges.extend(category, months) }
            })
    }

    /** Why the last bill could not be read by the cloud model, to be told once. */
    var trouble: String? = null

    /**
     * A bill this phone could not finish, read by the cloud model when you have turned that on. [statement]: whether a
     * PDF is one by its own figures. Null when it may not be sent, or could not be read. Not on the main thread.
     */
    fun bill(own: BillDraft?, pictures: () -> List<ByteArray>, seen: List<String>, statement: () -> Boolean): BillDraft? {
        val c = choice?.takeIf { it.bills } ?: return null
        if (!BillForm.needed(own) || !StatementGuard.allows(seen) || statement()) return null
        return try {
            val shots = pictures().ifEmpty { return null }.let { if (it.size == 1) BillReader.views(it.first()) else it }
            val (filled, tokens) = CloudModel(c, post).fill(BillForm.ASK, "Fill in the form for this bill.",
                shots.map { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }, BillForm.FORM)
            count("bills", tokens)
            BillForm.checked(filled, seen, LocalDate.now(), c.provider.label)
        } catch (e: IllegalArgumentException) {
            trouble = e.message
            null
        }
    }

    // ------------------------------------------------------------ how much it was used: counts only

    class Use(val questions: Long, val bills: Long, val tokens: Long)

    fun used(): Use = saved().let { Use(it["questions"] ?: 0, it["bills"] ?: 0, it["tokens"] ?: 0) }

    private fun saved(): Map<String, Long> = (session.main?.setting(USE)?.let { runCatching { Json.parse(it) }.getOrNull() } as? Map<*, *>)
        ?.takeIf { it["month"] == YearMonth.now().toString() }?.entries?.mapNotNull { (k, v) -> (v as? Long)?.let { k.toString() to it } }?.toMap().orEmpty()

    private fun count(what: String, tokens: Long) {
        val s = saved()
        runCatching { session.main?.setSetting(USE, Json.write(mapOf("month" to YearMonth.now().toString()) + s + mapOf(what to (s[what] ?: 0) + 1, "tokens" to (s["tokens"] ?: 0) + tokens))) }
    }

    private companion object { const val NAME = "cloud"; const val USE = "cloud.use" }
}
