package app.moneytracker.core

/** What a new PIN must be. An old one still opens the app. */
object Pins {
    /** Why this would be guessed at once, or null if it will do. */
    fun problem(pin: String): String? = when {
        pin.length < 6 -> "Use at least 6 digits."
        pin.toSet().size < 3 -> "Too easy to guess. Use more different digits."
        pin.zipWithNext().all { (a, b) -> (b - a + 10) % 10 == 1 } || pin.zipWithNext().all { (a, b) -> (a - b + 10) % 10 == 1 } ->
            "Too easy to guess. Don't use digits in a row."
        (2..pin.length / 2).any { n -> pin.length % n == 0 && pin.chunked(n).distinct().size == 1 } -> "Too easy to guess. Don't repeat a pattern."
        else -> null
    }
}
