package app.moneytracker.core

import java.time.LocalDate
import java.util.Currency
import java.util.Locale

/** A holiday. [budget] is for all of it, 0 for none; [limits] such as "hotel:60000,food:30000", or empty. */
data class Trip(val id: String, val name: String, val first: LocalDate, val last: LocalDate, val budget: Long = 0, val limits: String = "") {
    operator fun contains(day: LocalDate) = day in first..last
}

/** An amount in another currency, in hundredths. */
data class Foreign(val currency: String, val amount: Long) {
    override fun toString() = currency + " " + String.format(Locale.UK, "%,.2f", amount / 100.0)
}

/** What you said about a payment: its trip ("" for none, [Trips.AUTO] to leave it to the app) and what it was for. */
data class TripChoice(val trip: String, val kind: String)

data class TripPayment(val entry: Entry, val kind: String, val guessed: Boolean, val foreign: Foreign?)
data class TripKind(val key: String, val name: String, val pence: Long, val payments: Int, val limit: Long)
data class TripView(val trip: Trip, val payments: List<TripPayment>, val maybe: List<TripPayment>, val spent: Long, val kinds: List<TripKind>,
                    /** Cash taken out and cash payments typed in are both counted. */
                    val cashTwice: Boolean)

/**
 * What each holiday cost, by kind. A payment abroad during a trip is part of it by itself; one at home never is unless
 * you say so, and what you say is never changed. The laptop keeps to the same rules (Trips.java); test/fixtures/trips.txt
 * holds cases both must agree on.
 */
object Trips {
    const val AUTO = "auto"

    /** What a payment on a trip was for: its key and its name. */
    val KINDS = linkedMapOf("flights" to "Flights", "hotel" to "Hotels", "food" to "Food & drink", "transport" to "Local transport",
        "activities" to "Activities", "shopping" to "Shopping", "other" to "Other")

    private fun words(kind: String, words: String) = kind to Regex("(?<![a-z])($words)(?![a-z])", RegexOption.IGNORE_CASE)

    /** Looked for in this order: "hotel restaurant" is a hotel, "uber eats" food. */
    private val WORDS = listOf(
        words("food", "uber ?\\*? ?eats"),
        words("flights", "airlines?|airways|ryanair|easyjet|jet2|wizz ?air|lufthansa|emirates|klm|air india|indigo|vueling|flights?|skyscanner"),
        words("hotel", "hotels?|hostel|booking\\.com|airbnb|agoda|expedia|marriott|hilton|ibis|novotel|premier inn|travelodge|resort|guest ?house|vrbo|oyo"),
        words("transport", "uber|bolt|taxi|cab|lyft|grab|ola|metro|bus|coach|tram|rail|railway|train|trainline|ferry|car hire|car rental|rent ?a ?car|hertz|avis|europcar|sixt|parking|petrol|fuel|shell|esso|bp|airport express"),
        words("activities", "museum|gallery|tours?|zoo|aquarium|theme park|disneyland|getyourguide|viator|cinema|theatre|castle|cathedral|cable car|ski|diving|safari|attractions?"),
        words("food", "restaurant|ristorante|cafe|caf[eéÉ]|coffee|bar|pub|pizza|pizzeria|trattoria|bakery|boulangerie|bistro|grill|kitchen|mcdonald'?s?|burger|kfc|starbucks|costa|supermarket|spar|carrefour|lidl|aldi|billa"),
        words("shopping", "duty ?free|souvenirs?|gifts?|outlet|mall|zara|h&m|primark|ikea|market"))

    /** HSBC prints a payment abroad as "EUR 110.00 @ 1.1000". */
    private val RATE = Regex("\\b([A-Z]{3}) ([\\d,]+\\.\\d\\d) ?@")
    private val LAST_WORD = Regex("\\b([A-Z]{3})$")
    private val COUNTRIES by lazy { Locale.getISOCountries().map { Locale("", it).isO3Country }.toSet() }
    private val CURRENCIES by lazy { Currency.getAvailableCurrencies().map { it.currencyCode }.toSet() }
    private const val LATE = 3L // days a bank may take to date a payment made on the last day

    /** The foreign amount a payee's line holds, or null. */
    fun foreignIn(description: String, home: Country): Foreign? = RATE.findAll(description)
        .firstOrNull { it.groupValues[1] in CURRENCIES && it.groupValues[1] != home.currency }
        ?.let { Foreign(it.groupValues[1], Money.pence(it.groupValues[2])) }

    /** Monzo ends a card payment's line with the shop's country; a bank transfer's ends with whatever its sender wrote. */
    fun abroad(account: String, description: String, home: Country): Boolean = foreignIn(description, home) != null ||
        account == "Monzo" && home == Country.UK && "Reference:" !in description &&
        LAST_WORD.find(description)?.groupValues?.get(1).let { it != null && it != "GBR" && it in COUNTRIES }

    /** What a payment was probably for, from its payee, then from its category. */
    fun guess(description: String, category: String): String = WORDS.firstOrNull { it.second.containsMatchIn(description) }?.first ?: when (category) {
        "Eating out", "Groceries", "Food" -> "food"
        "Transport" -> "transport"
        "Entertainment" -> "activities"
        "Shopping", "Electronics & home", "Beauty" -> "shopping"
        else -> "other"
    }

    /** The category a payment typed in for a trip goes under in the month's figures. */
    fun categoryFor(kind: String) = when (kind) {
        "food" -> "Eating out"; "transport" -> "Transport"; "activities" -> "Entertainment"; "shopping" -> "Shopping"; else -> "Travel"
    }

    /**
     * How a payment of [pence] divides: "hotel" is all one kind, "hotel:30000,flights:20000" a booking for both.
     * If the amount has changed since, the first kind takes the difference.
     */
    fun parts(kind: String, pence: Long): Map<String, Long> {
        if (':' !in kind) return mapOf((if (kind in KINDS) kind else "other") to pence)
        val out = LinkedHashMap<String, Long>()
        for (p in kind.split(',')) p.split(':').let { (k, share) -> out[k] = (out[k] ?: 0) + share.toLong() }
        out.keys.first().let { out[it] = out[it]!! + pence - out.values.sum() }
        return out
    }

    /** Takes [back], what was refunded, off the parts, the first of them first. */
    fun less(parts: Map<String, Long>, back: Long): Map<String, Long> {
        var rest = back
        return parts.mapValues { (_, v) -> val off = if (rest > 0) minOf(rest, v) else rest; rest -= off; v - off }
    }

    private val SPLIT = Regex("[a-z]+:\\d{1,11}(,[a-z]+:\\d{1,11})*")

    /** "" or one kind, or a split into kinds. Also how a trip's limits are written. */
    fun fits(kind: String) = kind.isEmpty() || kind in KINDS || SPLIT.matches(kind) && kind.split(',').all { it.substringBefore(':') in KINDS }

    fun names(kind: String) = parts(kind, 0).keys.joinToString(" and ") { KINDS[it] ?: "Other" }

    /** The trip a payment abroad on this day belongs to: one it falls in, else one that ended just before. */
    fun on(trips: List<Trip>, day: LocalDate): Trip? = trips.firstOrNull { day in it }
        ?: trips.firstOrNull { day > it.last && day <= it.last.plusDays(LATE) }

    /** [regular]: whether a payee is paid regularly, such as rent; those are not asked about. */
    fun views(trips: List<Trip>, entries: List<Entry>, said: Map<String, TripChoice>, foreign: Map<String, Foreign>, home: Country,
              regular: (Entry) -> Boolean = { false }): List<TripView> {
        if (trips.isEmpty()) return emptyList()
        val order = trips.sortedWith(compareByDescending<Trip> { it.first }.thenBy { it.name })
        val known = trips.map { it.id }.toSet()
        val inside = order.associate { it.id to mutableListOf<TripPayment>() }
        val maybe = order.associate { it.id to mutableListOf<TripPayment>() }
        for (e in entries) {
            if (e.category in Categories.NOT_SPENDING) continue
            val s = said[e.id]
            val printed = foreign[e.id] ?: foreignIn(e.description, home)
            val away = printed != null || abroad(e.account, e.description, home)
            // A payment put on a trip since removed is left to the app again.
            val mine = s != null && s.trip != AUTO && (s.trip.isEmpty() || s.trip in known)
            val here = on(order, e.date)
            val kind = s?.kind.orEmpty()
            val p = TripPayment(e, kind.ifEmpty { guess(e.description, e.category) }, kind.isEmpty(), printed)
            val trip = if (mine) s!!.trip else if (away) here?.id else null
            if (!trip.isNullOrEmpty()) inside.getValue(trip) += p
            else if (!mine && here != null && !away && e.pence < 0 && e.date in here && !regular(e)) maybe.getValue(here.id) += p
        }
        return order.map { total(it, inside.getValue(it.id), maybe.getValue(it.id)) }
    }

    private fun total(t: Trip, payments: List<TripPayment>, maybe: List<TripPayment>): TripView {
        val limits = if (t.limits.isEmpty()) emptyMap() else parts(t.limits, t.limits.split(',').sumOf { it.substringAfter(':').toLong() })
        val split = payments.flatMap { p -> less(parts(p.kind, -p.entry.pence), p.entry.counted - p.entry.pence).entries }
        val out = payments.any { it.entry.category == "Cash" }
        return TripView(t, payments, maybe, -payments.sumOf { it.entry.counted },
            KINDS.map { (key, name) -> split.filter { it.key == key }.let { TripKind(key, name, it.sumOf { p -> p.value }, it.size, limits[key] ?: 0) } },
            out && payments.any { it.entry.account == "Cash" && it.entry.category != "Cash" })
    }

    /** What [amount] of a currency cost at [rate] of it to one of yours, in pence; null when that makes no sense. */
    fun converted(amount: String, rate: String): Long? = runCatching {
        val a = java.math.BigDecimal(amount.replace(",", "")); val r = java.math.BigDecimal(rate.replace(",", ""))
        a.movePointRight(2).divide(r, 0, java.math.RoundingMode.HALF_UP).longValueExact().takeIf { it in 1..100_000_000_00L }
    }.getOrNull()
}
