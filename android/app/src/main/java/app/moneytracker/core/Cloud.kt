package app.moneytracker.core

/**
 * What was sent and what came back: the HTTP status and the reply's words. Throws IOException when there is no answer.
 * [line] is told each line of a reply that comes in pieces, which is then left out of the words. [seconds] is the longest silence.
 */
typealias Post = (address: String, headers: Map<String, String>, body: String?, seconds: Int, line: ((String) -> Unit)?) -> Pair<Int, String>

/** The cloud services, off until you add your own key. Their addresses are fixed here, so no setting can send anything elsewhere. */
enum class Provider(val label: String, val short: String, val address: String, /** The word in its quickest models' names. */ val quick: String) {
    ANTHROPIC("Anthropic (Claude)", "Claude", "https://api.anthropic.com/v1/", "Haiku"),
    OPENAI("OpenAI", "OpenAI", "https://api.openai.com/v1/", "mini"),
    GEMINI("Google (Gemini)", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/", "Flash-Lite");

    val code: String get() = name.lowercase()

    companion object { fun of(code: Any?) = entries.firstOrNull { it.code == code } }
}

/**
 * Your choice on this phone. [bills]: may read a bill this phone could not. [questions]: may look things up to answer
 * you, and add or change budgets when you ask. [layouts]: may see the hidden outline of a new kind of statement. The key goes only in a request's header.
 */
data class CloudChoice(val provider: Provider, val key: String, val model: String = "", val bills: Boolean = false, val questions: Boolean = false, val layouts: Boolean = false) {
    override fun toString() = "CloudChoice(${provider.code}, $model, bills=$bills, questions=$questions, layouts=$layouts)" // never the key
}

/** The three services' ways of asking, as on the laptop (Models.java). Statements never come here, only the outline of one the app cannot make out ([Shape]): see [StatementGuard]. */
class CloudModel(private val choice: CloudChoice, private val post: Post, private val waits: List<Long> = listOf(1500, 4000)) {
    class Call(val id: String, val name: String, val arguments: Map<*, *>)

    /** One reply: words, the tools it wants, and the message to send back unchanged on the next turn. */
    class Turn(val text: String, val calls: List<Call>, val message: Map<*, *>, val tokens: Long, /** The model's thinking, never part of [text]. */ val thoughts: String = "")

    private val anthropic = choice.provider == Provider.ANTHROPIC

    /** The models this key may use, the ones that only draw, speak or listen left out. */
    fun models(): List<String> {
        val reply = send("models" + if (anthropic) "?limit=100" else "", null, 20)
        val all = ((reply as? Map<*, *>)?.get("data") as? List<*>).orEmpty().mapNotNull { ((it as? Map<*, *>)?.get("id") as? String)?.removePrefix("models/") }
        return all.filter { !NOT_FOR_THIS.containsMatchIn(it) }.ifEmpty { throw IllegalArgumentException("${choice.provider.label} listed no models for this key.") }
    }

    /** The filled-in form for some pictures. */
    fun fill(system: String, request: String, jpegs: List<String>, form: Map<String, Any?>): Pair<Any?, Long> {
        val parts = jpegs.map {
            if (anthropic) mapOf("type" to "image", "source" to mapOf("type" to "base64", "media_type" to "image/jpeg", "data" to it))
            else mapOf("type" to "image_url", "image_url" to mapOf("url" to "data:image/jpeg;base64,$it"))
        } + mapOf("type" to "text", "text" to request)
        val asked = body(system, listOf(mapOf("role" to "user", "content" to parts)), 6000) + if (anthropic)
            "output_config" to mapOf("format" to mapOf("type" to "json_schema", "schema" to form))
            else "response_format" to mapOf("type" to "json_schema", "json_schema" to mapOf("name" to "form", "strict" to true, "schema" to form))
        val t = read(send(path, asked, 180))
        return try { Json.parse(t.text.replace(Regex("^```(?:json)?|```$"), "")) to t.tokens }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException("The model's answer could not be read.") }
    }

    /** Told the service's name when it is busy and is about to be asked again. */
    var busy: (String) -> Unit = {}

    /** One turn of a conversation, told to [onText] as it comes. [tools]: name, description and inputSchema. */
    fun turn(system: String, messages: List<Any?>, tools: List<Tool>, onText: (String) -> Unit = {}): Turn {
        val offered = tools.map {
            if (anthropic) mapOf("name" to it.name, "description" to it.description, "input_schema" to it.schema)
            else mapOf("type" to "function", "function" to mapOf("name" to it.name, "description" to it.description, "parameters" to it.schema))
        }
        val asked = body(system, messages, 4000) + (if (offered.isEmpty()) emptyMap() else mapOf("tools" to offered)) + ("stream" to true) +
            (if (anthropic) emptyMap() else mapOf("stream_options" to mapOf("include_usage" to true)))
        // Thinking comes before the first word, and looking up a figure needs little: the least is asked for first. A model
        // without that setting refuses at once, and what it did take is remembered until the app closes.
        val levels = if (choice.provider == Provider.GEMINI) listOf("minimal", "low", null) else listOf("low", null)
        val known = choice.provider.code + " " + choice.model
        for (n in (taken[known] ?: 0)..levels.lastIndex) {
            val less = levels[n]?.let { if (anthropic) mapOf("output_config" to mapOf("effort" to it)) else mapOf("reasoning_effort" to it) }.orEmpty()
            try { return read(send(path, asked + less, 120, onText)).also { taken[known] = n } }
            catch (e: NotUnderstood) { if (n == levels.lastIndex) throw e }
        }
        throw unexpected()
    }

    /** The answers to a turn's calls, as the messages to add: one for each, or one holding them all. */
    fun answers(calls: List<Call>, results: List<Pair<String, Boolean>>): List<Map<String, Any?>> {
        val each = calls.zip(results) { c, (text, failed) ->
            if (anthropic) mapOf("type" to "tool_result", "tool_use_id" to c.id, "content" to text, "is_error" to failed)
            else mapOf("role" to "tool", "tool_call_id" to c.id, "content" to text)
        }
        return if (anthropic) listOf(mapOf("role" to "user", "content" to each)) else each
    }

    private val path get() = if (anthropic) "messages" else "chat/completions"

    // [most] is doubled where the service counts its thinking towards it.
    private fun body(system: String, messages: List<Any?>, most: Int): Map<String, Any?> = mapOf("model" to choice.model) + when (choice.provider) {
        Provider.ANTHROPIC -> mapOf("system" to system, "messages" to messages, "max_tokens" to most * 2)
        else -> mapOf<String, Any?>("messages" to listOf(mapOf("role" to "system", "content" to system)) + messages) +
            if (choice.provider == Provider.OPENAI) mapOf("max_completion_tokens" to most * 2, "store" to false) else emptyMap() // not kept in their logs of calls
    }

    private fun read(reply: Any?): Turn {
        val m = reply as? Map<*, *> ?: throw unexpected()
        val usage = m["usage"] as? Map<*, *> ?: emptyMap<String, Any?>()
        fun count(vararg keys: String) = keys.sumOf { usage[it] as? Long ?: 0L }
        if (anthropic) {
            if (m["stop_reason"] == "refusal") throw IllegalArgumentException("The model declined to answer.")
            val blocks = (m["content"] as? List<*> ?: throw unexpected())
            val each = blocks.filterIsInstance<Map<*, *>>()
            val (answer, thought) = Thoughts.split(each.filter { it["type"] == "text" }.joinToString("") { it["text"].toString() })
            return Turn(answer,
                each.filter { it["type"] == "tool_use" }.map { Call(it["id"].toString(), it["name"].toString(), it["input"] as? Map<*, *> ?: emptyMap<String, Any?>()) },
                mapOf("role" to "assistant", "content" to blocks), count("input_tokens", "output_tokens"),
                thoughts(each.filter { it["type"] == "thinking" }.joinToString("\n") { it["thinking"]?.toString().orEmpty() }, thought))
        }
        val message = ((m["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("message") as? Map<*, *> ?: throw unexpected()
        if (!(message["refusal"] as? String).isNullOrBlank()) throw IllegalArgumentException("The model declined to answer.")
        val calls = (message["tool_calls"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { t ->
            val f = t["function"] as? Map<*, *> ?: return@mapNotNull null
            // Arguments that cannot be read become none, which the tool's own check refuses.
            Call(t["id"].toString(), f["name"].toString(), runCatching { Json.parse(f["arguments"].toString()) }.getOrNull() as? Map<*, *> ?: emptyMap<String, Any?>())
        }
        val (answer, thought) = Thoughts.split(message["content"] as? String ?: "")
        return Turn(answer, calls, message, count("prompt_tokens", "completion_tokens"), thoughts(m["thinking"], message["reasoning_content"], thought))
    }

    private fun thoughts(vararg parts: Any?) = parts.mapNotNull { (it as? String)?.let { t -> Thoughts.split(t).let { (a, b) -> "$a\n$b" } }?.trim()?.ifEmpty { null } }.joinToString("\n")

    private fun unexpected() = IllegalArgumentException("${choice.provider.label} gave an unexpected reply.")

    /** The service refused how it was asked (400), rather than who asked. */
    private class NotUnderstood(says: String) : IllegalArgumentException(says)

    private fun send(path: String, body: Map<String, Any?>?, seconds: Int, onText: ((String) -> Unit)? = null): Any? {
        val who = choice.provider.label
        val headers = if (anthropic) mapOf("x-api-key" to choice.key, "anthropic-version" to "2026-10-21") else mapOf("Authorization" to "Bearer ${choice.key}")
        var pieces: Streamed? = null
        fun once(): Pair<Int, String> {
            val s = onText?.let { Streamed(anthropic, it) }
            pieces = s
            return try {
                val r = post(choice.provider.address + path, headers, body?.let(Json::write), seconds, s?.let { it::line })
                if (s != null && s.failed != 0) s.failed to "" else r
            } catch (e: java.net.SocketTimeoutException) {
                throw IllegalArgumentException("$who took too long: nothing came for $seconds seconds. Try again, or choose a faster model in Settings, such as one with ${choice.provider.quick} in its name.")
            } catch (e: java.io.IOException) {
                throw IllegalArgumentException(if (s?.started == true) "The connection to $who was lost partway through the answer. Try again." else "$who could not be reached. Check your internet connection.")
            }
        }
        var reply = once()
        // Often over in seconds, so it is worth asking again. A refused key or a used-up credit is not.
        for (wait in waits) if (reply.first in AGAIN) { busy(who); Thread.sleep(wait); reply = once() }
        val (status, text) = reply
        // The reply's own words are left out: they can repeat what was sent.
        when (status) {
            200 -> {
                val s = pieces
                if (s == null || !s.started) return try { Json.parse(text) } catch (e: IllegalArgumentException) { throw unexpected() }
                if (!s.finished) throw IllegalArgumentException("$who stopped partway through the answer. Try again.")
                return s.whole()
            }
            400 -> throw NotUnderstood("$who replied with error 400. Another model may work: choose one in Settings.")
            401, 403 -> throw IllegalArgumentException("$who refused the key.")
            404 -> throw IllegalArgumentException("$who does not know that model. Choose another in Settings.")
            429 -> throw IllegalArgumentException("$who is busy, or your credit there has run out. Try again later.")
            503, 529 -> throw IllegalArgumentException("$who is overloaded right now. This is at their end, not your key or this app. Try again in a few minutes, or choose another model in Settings.")
            else -> throw IllegalArgumentException("$who replied with error $status.")
        }
    }

    companion object {
        private val taken = java.util.concurrent.ConcurrentHashMap<String, Int>()
        private val AGAIN = setOf(500, 502, 503, 504, 529)
        private val NOT_FOR_THIS = Regex("embed|tts|whisper|dall-e|image|audio|realtime|moderation|transcribe|sora|veo|imagen|aqa|babbage|davinci|instruct|lyria", RegexOption.IGNORE_CASE)

        fun looksLikeKey(key: String) = Regex("[\\x21-\\x7e]{16,300}").matches(key)
    }
}
