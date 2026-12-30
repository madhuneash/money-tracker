package app.moneytracker.core

/**
 * Some models write their thinking into the same text as the answer, between marks such as <think> and </think>.
 * This takes the two apart, so that only the answer is shown as one.
 */
object Thoughts {
    private const val NAMES = "think|thinking|thought|thoughts|reasoning"
    private val OPEN = Regex("<(?:$NAMES)>|<\\|channel>\\s*(?:$NAMES)\\b", RegexOption.IGNORE_CASE)
    private val CLOSE = Regex("</(?:$NAMES)>|<channel\\|>", RegexOption.IGNORE_CASE)
    /** The start of a mark whose end has not come yet. */
    private val CUT = Regex("<[/|]?[a-z]{0,10}[|]?$", RegexOption.IGNORE_CASE)

    /** The answer, then the thinking. [whole]: false while more is still to come. */
    fun split(text: String, whole: Boolean = true): Pair<String, String> {
        val answer = StringBuilder(); val thinking = StringBuilder()
        var rest = if (whole) text else text.replace(CUT, "")
        // An end without a start: all before it was thinking.
        val end = CLOSE.find(rest)
        if (end != null && (OPEN.find(rest)?.range?.first ?: Int.MAX_VALUE) > end.range.first) { thinking.append(rest, 0, end.range.first); rest = rest.substring(end.range.last + 1) }
        while (true) {
            val open = OPEN.find(rest) ?: break
            answer.append(rest, 0, open.range.first)
            val after = rest.substring(open.range.last + 1)
            val close = CLOSE.find(after)
            if (thinking.isNotEmpty()) thinking.append("\n")
            thinking.append(after, 0, close?.range?.first ?: after.length)
            rest = close?.let { after.substring(it.range.last + 1) } ?: ""
        }
        return answer.append(rest).toString().trim() to thinking.toString().trim()
    }
}
