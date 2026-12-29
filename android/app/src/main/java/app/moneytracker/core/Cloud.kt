package app.moneytracker.core

/** What was sent and what came back: the HTTP status and the reply's words. Throws IOException when there is no answer. */
typealias Post = (address: String, headers: Map<String, String>, body: String?, seconds: Int) -> Pair<Int, String>

/** The cloud services, off until you add your own key. Their addresses are fixed here, so no setting can send anything elsewhere. */
enum class Provider(val label: String, val short: String, val address: String) {
    ANTHROPIC("Anthropic (Claude)", "Claude", "https://api.anthropic.com/v1/"),
    OPENAI("OpenAI", "OpenAI", "https://api.openai.com/v1/"),
    GEMINI("Google (Gemini)", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/");

    val code: String get() = name.lowercase()

    companion object { fun of(code: Any?) = entries.firstOrNull { it.code == code } }
}

/**
 * Your choice on this phone. [bills]: may read a bill this phone could not. [questions]: may look things up to answer
 * you, and add or change budgets when you ask. The key goes only in a request's header.
 */
data class CloudChoice(val provider: Provider, val key: String, val model: String = "", val bills: Boolean = false, val questions: Boolean = false) {
    override fun toString() = "CloudChoice(${provider.code}, $model, bills=$bills, questions=$questions)" // never the key
}

/** The three services' ways of asking, as on the laptop (Models.java). Statements never come here: see [StatementGuard]. */
class CloudModel(private val choice: CloudChoice, private val post: Post) {
    class Call(val id: String, val name: String, val arguments: Map<*, *>)

    /** One reply: words, the tools it wants, and the message to send back unchanged on the next turn. */
    class Turn(val text: String, val calls: List<Call>, val message: Map<*, *>, val tokens: Long)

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
        return try { Json.parse(t.text.trim().replace(Regex("^```(?:json)?|```$"), "")) to t.tokens }
            catch (e: IllegalArgumentException) { throw IllegalArgumentException("The model's answer could not be read.") }
    }

    /** One turn of a conversation. [tools]: name, description and inputSchema. */
    fun turn(system: String, messages: List<Any?>, tools: List<Tool>): Turn {
        val offered = tools.map {
            if (anthropic) mapOf("name" to it.name, "description" to it.description, "input_schema" to it.schema)
            else mapOf("type" to "function", "function" to mapOf("name" to it.name, "description" to it.description, "parameters" to it.schema))
        }
        return read(send(path, body(system, messages, 4000) + if (offered.isEmpty()) emptyMap() else mapOf("tools" to offered), 120))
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
            return Turn(each.filter { it["type"] == "text" }.joinToString("") { it["text"].toString() },
                each.filter { it["type"] == "tool_use" }.map { Call(it["id"].toString(), it["name"].toString(), it["input"] as? Map<*, *> ?: emptyMap<String, Any?>()) },
                mapOf("role" to "assistant", "content" to blocks), count("input_tokens", "output_tokens"))
        }
        val message = ((m["choices"] as? List<*>)?.firstOrNull() as? Map<*, *>)?.get("message") as? Map<*, *> ?: throw unexpected()
        if (!(message["refusal"] as? String).isNullOrBlank()) throw IllegalArgumentException("The model declined to answer.")
        val calls = (message["tool_calls"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull { t ->
            val f = t["function"] as? Map<*, *> ?: return@mapNotNull null
            // Arguments that cannot be read become none, which the tool's own check refuses.
            Call(t["id"].toString(), f["name"].toString(), runCatching { Json.parse(f["arguments"].toString()) }.getOrNull() as? Map<*, *> ?: emptyMap<String, Any?>())
        }
        return Turn(message["content"] as? String ?: "", calls, message, count("prompt_tokens", "completion_tokens"))
    }

    private fun unexpected() = IllegalArgumentException("${choice.provider.label} gave an unexpected reply.")

    private fun send(path: String, body: Map<String, Any?>?, seconds: Int): Any? {
        val who = choice.provider.label
        val headers = if (anthropic) mapOf("x-api-key" to choice.key, "anthropic-version" to "2026-10-21") else mapOf("Authorization" to "Bearer ${choice.key}")
        val (status, text) = try { post(choice.provider.address + path, headers, body?.let(Json::write), seconds) }
            catch (e: java.io.IOException) { throw IllegalArgumentException("$who did not answer. Check your internet connection.") }
        // The reply's own words are left out: they can repeat what was sent.
        when (status) {
            200 -> return try { Json.parse(text) } catch (e: IllegalArgumentException) { throw unexpected() }
            401, 403 -> throw IllegalArgumentException("$who refused the key.")
            404 -> throw IllegalArgumentException("$who does not know that model. Choose another in Settings.")
            429 -> throw IllegalArgumentException("$who is busy, or your credit there has run out. Try again later.")
            else -> throw IllegalArgumentException("$who replied with error $status.")
        }
    }

    companion object {
        private val NOT_FOR_THIS = Regex("embed|tts|whisper|dall-e|image|audio|realtime|moderation|transcribe|sora|veo|imagen|aqa|babbage|davinci|instruct|lyria", RegexOption.IGNORE_CASE)

        fun looksLikeKey(key: String) = Regex("[\\x21-\\x7e]{16,300}").matches(key)
    }
}
