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
 * The cloud model you may turn on for this phone, and the conversations on the Ask tab. They are kept in each country's
 * locked database; your choice and key stay sealed apart from it (Vault.keepSecret). A statement has no way here, only the hidden outline of a new kind.
 */
class Cloud(private val session: Session) {
    /** Null until a key is saved. */
    var choice by mutableStateOf<CloudChoice?>(null)
        private set
    val talk = mutableStateListOf<Said>()
    /** The saved conversations of the country shown, the latest first. */
    var chats by mutableStateOf<List<Chat>>(emptyList())
        private set
    /** The saved conversation [talk] is; null for a new one. */
    private var chat: String? = null
    var asking by mutableStateOf(false)
        private set
    /** While asking: what is being done, and the answer's words so far. */
    var doing by mutableStateOf("")
        private set
    var words by mutableStateOf("")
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
            else CloudChoice(provider, m["key"].toString(), m["model"].toString(), m["bills"] == true, m["questions"] == true, m["layouts"] == true)
    }

    fun close() { stop(); talk.clear(); chat = null; chats = emptyList(); choice = null }

    fun save(c: CloudChoice?) {
        val text = c?.let { Json.write(mapOf("provider" to it.provider.code, "key" to it.key, "model" to it.model, "bills" to it.bills, "questions" to it.questions, "layouts" to it.layouts)) }
        session.withKey { session.vault.keepSecret(NAME, text, it) }
        choice = c
    }

    /** The models a new key may use; the key is kept only once one is chosen. Not on the main thread. */
    fun models(provider: Provider, key: String): List<String> {
        require(CloudModel.looksLikeKey(key)) { "That does not look like a key." }
        return CloudModel(CloudChoice(provider, key), post).models()
    }

    /** Starts a new conversation; the one before it stays saved. */
    fun fresh() { stop(); talk.clear(); chat = null }

    /** Goes on with the latest conversation about the country now shown. */
    fun resume() {
        fresh()
        chats = runCatching { session.repo?.chats() }.getOrNull().orEmpty()
        chats.firstOrNull()?.let { openChat(it.id) }
    }

    fun openChat(id: String) {
        val c = session.repo?.chat(id) ?: return
        stop(); talk.clear(); talk += c.said; chat = id
    }

    fun deleteChat(id: String) {
        session.repo?.deleteChat(id)
        if (chat == id) fresh()
        chats = session.repo?.chats().orEmpty()
    }

    /** Takes an answer out of sight, and out of what the model is told next. */
    fun report(at: Int, why: String) {
        val s = talk.getOrNull(at)?.takeIf { !it.mine } ?: return
        talk[at] = s.copy(reported = why)
        keep()
    }

    private fun keep() {
        val r = session.repo ?: return
        val id = chat ?: java.util.UUID.randomUUID().toString().also { chat = it }
        // An answer is still shown when it could not be kept, such as on a full phone.
        runCatching { r.saveChat(id, talk.toList()); chats = r.chats() }
    }

    fun stop() { job?.cancel(); job = null; current = null; asking = false; doing = ""; words = "" }

    fun ask(question: String) {
        val c = choice?.takeIf { it.questions } ?: return
        val asked = question.trim().take(500)
        if (asked.isEmpty() || asking) return
        talk += Said(true, asked)
        keep()
        asking = true; doing = ""; words = ""
        val books = books()
        // The model's only way to your money: the app's own read-only MCP server.
        val mcp = Mcp(McpServer(books)::handle)
        val before = talk.toList()
        val mine = current
        // Once stopped, nothing more is sent, not even a second try.
        val model = CloudModel(c, { a, h, b, s, line ->
            fun go() = require(current === mine) { "Stopped." }
            go(); post(a, h, b, s, line?.let { l -> { x: String -> go(); l(x) } })
        })
        job = MainScope().launch {
            val (said, tokens) = try {
                withContext(Dispatchers.IO) { Ask.answer(model, mcp, books.country, books.today, before) { d, w -> if (current === mine) { if (d.isNotEmpty()) doing = d; words = w } } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Said(false, "Something went wrong. Try again.", trouble = true) to 0L
            }
            if (!isActive || !session.unlocked) return@launch
            count("questions", tokens)
            talk += said
            keep()
            asking = false; doing = ""; words = ""
        }
    }

    private fun books(): Books {
        val r = session.repo!!
        val country = session.country
        val mine = Any().also { current = it }
        fun <T> now(use: (Repository) -> T): T { require(current === mine) { "Stopped." }; return session.withRepo(country, use) }
        return Books(country, LocalDate.now(), session.entries, session.shown, session.categories, session.parents, { now { it.budgetList() } },
            session.trips, session.savingsStart, { id -> now { it.itemsOf(id) } }, r.withItems())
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

    /** Fills in [Shape.FORM] for a statement's hidden outline, when you have turned that on; null when not. Not on the main thread. */
    fun layouts(): ((String) -> Any?)? {
        val c = choice?.takeIf { it.layouts && it.model.isNotBlank() } ?: return null
        return { page -> CloudModel(c, post).fill(Shape.SYSTEM, page, emptyList(), Shape.FORM).let { (filled, tokens) -> count("layouts", tokens); filled } }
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
