package app.moneytracker.core

/** A small JSON reader and writer (Json.java on the laptop): Map, List, String, Long, Double, Boolean and null. */
object Json {
    fun parse(text: String): Any? = Reader(text).run { value().also { space(); require(at == s.length) { "Unexpected text after JSON" } } }

    private class Reader(val s: String) {
        var at = 0
        private var depth = 0

        fun space() { while (at < s.length && s[at].isWhitespace()) at++ }
        private fun next(): Char { space(); require(at < s.length) { "Unexpected end of JSON" }; return s[at] }
        private fun expect(c: Char) { require(next() == c) { "Expected $c at $at" }; at++ }

        fun value(): Any? {
            require(++depth <= 32) { "JSON is nested too deeply" }
            return read().also { depth-- }
        }

        private fun read(): Any? {
            when (next()) {
                '{' -> {
                    at++
                    val m = LinkedHashMap<String, Any?>()
                    if (next() == '}') { at++; return m }
                    while (true) {
                        val k = string()
                        expect(':')
                        m[k] = value()
                        if (next() == ',') { at++; continue }
                        expect('}')
                        return m
                    }
                }
                '[' -> {
                    at++
                    val l = ArrayList<Any?>()
                    if (next() == ']') { at++; return l }
                    while (true) {
                        l += value()
                        if (next() == ',') { at++; continue }
                        expect(']')
                        return l
                    }
                }
                '"' -> return string()
            }
            for ((word, v) in listOf("true" to true, "false" to false, "null" to null)) if (s.startsWith(word, at)) { at += word.length; return v }
            val start = at
            while (at < s.length && s[at] in "+-.eE0123456789") at++
            val n = s.substring(start, at)
            return if (n.any { it in ".eE" }) n.toDouble() else n.toLong()
        }

        private fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (at < s.length) {
                val c = s[at++]
                if (c == '"') return b.toString()
                if (c != '\\') { b.append(c); continue }
                require(at < s.length) { "Unterminated string" }
                when (val e = s[at++]) {
                    'n' -> b.append('\n'); 't' -> b.append('\t'); 'r' -> b.append('\r'); 'b' -> b.append('\b'); 'f' -> b.append('\u000C')
                    'u' -> { require(at + 4 <= s.length) { "Unterminated string" }; b.append(s.substring(at, at + 4).toInt(16).toChar()); at += 4 }
                    else -> b.append(e)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }
    }

    fun write(v: Any?): String = StringBuilder().also { put(v, it) }.toString()

    private fun put(v: Any?, b: StringBuilder) {
        when (v) {
            null -> b.append("null")
            is Number, is Boolean -> b.append(v)
            is Map<*, *> -> { b.append('{'); v.entries.forEachIndexed { i, (k, x) -> if (i > 0) b.append(','); quote(k.toString(), b); b.append(':'); put(x, b) }; b.append('}') }
            is Iterable<*> -> { b.append('['); v.forEachIndexed { i, x -> if (i > 0) b.append(','); put(x, b) }; b.append(']') }
            else -> quote(v.toString(), b)
        }
    }

    private fun quote(s: String, b: StringBuilder) {
        b.append('"')
        for (c in s) when {
            c == '"' || c == '\\' -> b.append('\\').append(c)
            c < ' ' -> b.append("\\u").append(c.code.toString(16).padStart(4, '0'))
            else -> b.append(c)
        }
        b.append('"')
    }
}
