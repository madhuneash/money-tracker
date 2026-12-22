package app.moneytracker.core

/**
 * Some phones hand back messages with web codes or escapes left in them (&#39;, &rarr;, <b>, a backslash and n).
 * This turns them into plain words, and arrows into "then", which every phone's font can show.
 */
object Words {
    private val NAMED = mapOf("apos" to "'", "quot" to "\"", "amp" to "&", "lt" to "<", "gt" to ">", "nbsp" to " ",
        "rarr" to "→", "rsaquo" to "›", "raquo" to "»", "rsquo" to "'", "lsquo" to "'", "ldquo" to "\"", "rdquo" to "\"",
        "hellip" to "…", "ndash" to "–", "mdash" to "–", "middot" to "·", "bull" to "•")
    private val CODE = Regex("&(#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});")
    private val TAG = Regex("</?[a-zA-Z][^<>]{0,200}>")

    fun plain(message: String): String = message
        .replace(Regex("(?i)<br\\s*/?>|</p>"), " ").replace(TAG, "")
        .replace(CODE) { m ->
            val code = m.groupValues[1]
            val number = when {
                code.startsWith("#x", ignoreCase = true) -> code.drop(2).toInt(16)
                code.startsWith("#") -> code.drop(1).toInt()
                else -> return@replace NAMED[code.lowercase()] ?: m.value
            }
            if (Character.isValidCodePoint(number) && !Character.isISOControl(number)) String(Character.toChars(number)) else " "
        }
        .replace("\\n", " ").replace("\\'", "'").replace("\\\"", "\"")
        .replace(Regex("\\s*[→›»➔➜]\\s*"), ", then ")
        .replace(Regex("\\s+"), " ").trim()
}
