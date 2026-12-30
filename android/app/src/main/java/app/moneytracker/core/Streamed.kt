package app.moneytracker.core

/**
 * Puts a reply that arrives in pieces ("data: ..." lines) back together as the whole reply it would have been, so the
 * rest of the app reads both alike. [onText] is told the answer's words so far, never the thinking, to show them as they come.
 */
class Streamed(private val anthropic: Boolean, private val onText: (String) -> Unit) {
    /** The status of an error sent in place of the rest; 0 when there was none. */
    var failed = 0
        private set
    /** Whether the service said it had finished. Without that, the end is missing. */
    var finished = false
        private set
    var started = false
        private set
    private val words = StringBuilder()
    private val thinking = StringBuilder()
    private val usage = LinkedHashMap<String, Any?>()
    // Anthropic: the blocks in order, and the words of a tool's arguments until they are whole.
    private val blocks = sortedMapOf<Long, MutableMap<String, Any?>>()
    private val partial = HashMap<Long, StringBuilder>()
    private var stop: Any? = null
    // The others: one message, and its calls.
    private val message = linkedMapOf<String, Any?>("role" to "assistant", "content" to null)
    private val calls = ArrayList<MutableMap<String, Any?>>()
    private val places = HashMap<Long, MutableMap<String, Any?>>()

    fun line(line: String) {
        if (!line.startsWith("data:")) return
        val data = line.substring(5).trim()
        if (data.isEmpty()) return
        if (data == "[DONE]") { finished = true; return }
        val parsed = Json.parse(data)
        val m = (if (parsed is List<*>) parsed.firstOrNull() else parsed) as? Map<*, *> ?: return
        (m["error"] as? Map<*, *>)?.let { e ->
            failed = (e["code"] as? Long)?.toInt()?.takeIf { it in 400..599 } ?: if (e["type"] == "overloaded_error") 529 else if (e["type"] == "rate_limit_error") 429 else 500
            return
        }
        started = true
        if (anthropic) block(m) else piece(m)
    }

    private fun say(more: String) { if (more.isNotEmpty()) { words.append(more); onText(Thoughts.split(words.toString(), whole = false).first) } }

    @Suppress("UNCHECKED_CAST")
    private fun block(m: Map<*, *>) {
        val at = m["index"] as? Long ?: 0
        when (m["type"]) {
            "message_start" -> usage += ((m["message"] as? Map<*, *>)?.get("usage") as? Map<String, Any?>).orEmpty()
            "content_block_start" -> blocks[at] = LinkedHashMap(m["content_block"] as? Map<String, Any?> ?: return).also { say(it["text"] as? String ?: "") }
            "content_block_delta" -> {
                val b = blocks[at] ?: return
                val d = m["delta"] as? Map<*, *> ?: return
                fun add(key: String) { b[key] = (b[key] as? String).orEmpty() + (d[key] as? String).orEmpty() }
                when (d["type"]) {
                    "text_delta" -> { add("text"); say(d["text"] as? String ?: "") }
                    "thinking_delta" -> add("thinking")
                    "signature_delta" -> add("signature")
                    "input_json_delta" -> partial.getOrPut(at) { StringBuilder() }.append(d["partial_json"] as? String ?: "")
                }
            }
            "message_delta" -> {
                stop = (m["delta"] as? Map<*, *>)?.get("stop_reason") ?: stop
                usage += (m["usage"] as? Map<String, Any?>).orEmpty()
            }
            "message_stop" -> finished = true
        }
    }

    private fun piece(m: Map<*, *>) {
        (m["usage"] as? Map<*, *>)?.forEach { (k, v) -> usage[k.toString()] = v }
        val choice = (m["choices"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: return
        if (choice["finish_reason"] != null) finished = true
        val delta = choice["delta"] as? Map<*, *> ?: return
        // A piece marked as thinking, not as part of the answer.
        if (((delta["extra_content"] as? Map<*, *>)?.get("google") as? Map<*, *>)?.get("thought") == true) { thinking.append(delta["content"] as? String ?: ""); return }
        for ((k, v) in delta) when (k) {
            "role" -> {}
            "content" -> if (v is String) { say(v); message["content"] = words.toString() }
            "tool_calls" -> (v as? List<*>)?.filterIsInstance<Map<*, *>>()?.forEach(::call)
            "reasoning_content", "reasoning" -> if (v is String) thinking.append(v)
            "refusal" -> if (v is String) message["refusal"] = (message["refusal"] as? String).orEmpty() + v
            else -> if (v != null) message[k.toString()] = v // such as Gemini's signature, which has to go back unchanged
        }
    }

    /** A call comes whole, or its arguments in pieces at one index. Some services leave the index out, or repeat it with a new id. */
    private fun call(p: Map<*, *>) {
        val at = p["index"] as? Long
        val id = (p["id"] as? String).orEmpty()
        val known = (if (at != null) places[at] else calls.lastOrNull()?.takeIf { id.isEmpty() || it["id"] == id })?.takeIf { id.isEmpty() || it["id"] == id }
        val c = known ?: linkedMapOf<String, Any?>("type" to "function").also { calls += it; if (at != null) places[at] = it }
        for ((k, v) in p) when (k) {
            "index" -> {}
            "function" -> {
                val f = LinkedHashMap((c["function"] as? Map<*, *>).orEmpty())
                (v as? Map<*, *>)?.forEach { (n, x) -> f[n] = if (n == "arguments") (f[n] as? String).orEmpty() + (x ?: "") else x ?: f[n] }
                c["function"] = f
            }
            else -> if (v != null && v != "") c[k.toString()] = v
        }
    }

    fun whole(): Map<String, Any?> {
        if (anthropic) {
            for ((at, words) in partial) blocks[at]?.let { b -> b["input"] = runCatching { Json.parse(words.toString()) }.getOrNull() ?: emptyMap<String, Any?>() }
            return mapOf("content" to blocks.values.toList(), "stop_reason" to stop, "usage" to usage)
        }
        if (calls.isNotEmpty()) message["tool_calls"] = calls
        return mapOf("choices" to listOf(mapOf("message" to message)), "usage" to usage, "thinking" to thinking.toString())
    }
}
