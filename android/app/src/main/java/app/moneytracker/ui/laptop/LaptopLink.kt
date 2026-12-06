package app.moneytracker.ui.laptop

import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.LocalDate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The only network code in the app. It talks to your laptop's phone link over TLS 1.3 and trusts
 * exactly one certificate: the one you checked when pairing. Only private network addresses are allowed.
 * What is sent: your question, the category names and today's date. Never transactions.
 */
class LaptopLink(private val host: String, private val port: Int, private val pin: String?, private val token: String?) {

    class Failure(message: String) : Exception(message)

    /** Reads the laptop's certificate without sending anything, so you can compare it with the laptop's screen. */
    fun certificate(): String {
        var seen: X509Certificate? = null
        val conn = open("/hello", capture = { seen = it })
        try { conn.responseCode } catch (_: Exception) { }
        conn.disconnect()
        return fingerprint(seen ?: throw Failure("No answer from $host:$port. Is the phone link running on the laptop?"))
    }

    fun pair(code: String): String = JSONObject(post("/pair", JSONObject().put("code", code))).getString("token")

    fun hello() { post("/hello", JSONObject()) }

    /** Sends this phone's data and gets the laptop's merged set back, over the same pinned connection. */
    fun sync(payload: JSONObject): JSONObject = JSONObject(post("/sync", payload))

    fun ask(question: String, categories: List<String>, today: LocalDate): Filter {
        val body = JSONObject().put("question", question).put("categories", JSONArray(categories)).put("today", today.toString())
        return Filter.from(JSONObject(post("/ask", body)).getJSONObject("query"))
    }

    private fun post(path: String, body: JSONObject): String {
        val conn = open(path)
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            if (status !in 200..299) throw Failure(runCatching { JSONObject(text).getString("error") }.getOrDefault("The laptop replied with error $status."))
            return text
        } catch (e: Failure) {
            throw e
        } catch (e: javax.net.ssl.SSLException) {
            throw Failure("The laptop's certificate has changed. If you reinstalled it, pair again; otherwise something is pretending to be it.")
        } catch (e: java.io.IOException) {
            throw Failure("Could not reach the laptop at $host. Check you are on the same Wi-Fi and the phone link is running.")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(path: String, capture: ((X509Certificate) -> Unit)? = null): HttpsURLConnection {
        val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: throw Failure("Unknown address $host.")
        if (!private(address)) throw Failure("Only addresses on your own network can be used.")
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException()
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val cert = chain.firstOrNull() ?: throw java.security.cert.CertificateException("No certificate")
                capture?.invoke(cert)
                // Pinned: only the certificate checked at pairing is accepted.
                if (capture == null && fingerprint(cert) != pin) throw java.security.cert.CertificateException("Certificate changed")
                if (capture != null) throw java.security.cert.CertificateException("Captured only")
            }
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val tls = SSLContext.getInstance("TLSv1.3").apply { init(null, arrayOf<TrustManager>(trust), null) }
        return (URL("https", address.hostAddress, port, path).openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = tls.socketFactory
            hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true } // the pin above replaces the name check
            connectTimeout = 5_000
            readTimeout = 75_000 // the model can take up to a minute
            useCaches = false
        }
    }

    companion object {
        /** Same grouping as the laptop prints. */
        fun fingerprint(cert: X509Certificate): String {
            val d = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            return (0 until 16 step 2).joinToString(" ") { String.format(Locale.UK, "%02X%02X", d[it], d[it + 1]) }
        }

        /** Home networks and Tailscale, as on the laptop. */
        fun private(a: InetAddress): Boolean {
            if (a.isSiteLocalAddress || a.isLoopbackAddress) return true
            val b = a.address
            return b.size == 4 && (b[0].toInt() and 0xff) == 100 && (b[1].toInt() and 0xc0) == 64
        }
    }
}

private val MONTH_NAME = java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK)

/** The filter the laptop's model made from a question, applied here to the phone's own data. */
data class Filter(val from: LocalDate?, val to: LocalDate?, val categories: List<String>, val words: List<String>,
                  val accounts: List<String>, val received: Boolean, val groupBy: String) {

    data class Answer(val total: Long, val matches: List<Entry>, val groups: List<Pair<String, Long>>, val reading: String)

    fun apply(entries: List<Entry>): Answer {
        val matches = entries.filter { e ->
            (from == null || !e.date.isBefore(from)) && (to == null || !e.date.isAfter(to)) &&
                (categories.isEmpty() || e.category in categories) &&
                (accounts.isEmpty() || e.account in accounts) &&
                (words.isEmpty() || words.any { (e.description + " " + e.note).lowercase(Locale.UK).contains(it) }) &&
                if (received) e.pence > 0 && e.category != Categories.TRANSFER
                else e.category !in Categories.NOT_SPENDING || (categories.isNotEmpty() && e.category in categories && e.category != Categories.TRANSFER)
        }
        val signed = { e: Entry -> if (received) e.pence else -e.pence }
        val groups = when (groupBy) {
            "category" -> matches.groupBy { it.category }
            "account" -> matches.groupBy { it.account }
            "month" -> matches.groupBy { it.date.toString().take(7) }
            "merchant" -> matches.groupBy { Categories.keyOf(it.description).ifEmpty { it.description } }
            else -> emptyMap()
        }.map { (k, v) -> k to v.sumOf(signed) }.sortedWith(if (groupBy == "month") compareBy { it.first } else compareByDescending { it.second })
            .map { (k, v) -> (if (groupBy == "month") java.time.YearMonth.parse(k).format(MONTH_NAME) else k) to v }
        val reading = listOfNotNull(
            if (received) "money in" else "spending",
            "${from ?: "start"} to ${to ?: "today"}",
            categories.takeIf { it.isNotEmpty() }?.joinToString(", "),
            words.takeIf { it.isNotEmpty() }?.joinToString(", ") { "\"$it\"" },
            accounts.takeIf { it.isNotEmpty() }?.joinToString(", "),
        ).joinToString(" · ")
        return Answer(matches.sumOf(signed), matches, groups, reading)
    }

    companion object {
        fun from(o: JSONObject): Filter {
            fun date(k: String) = o.optString(k).takeIf { it.isNotBlank() && it != "null" }?.let(LocalDate::parse)
            fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            return Filter(date("from"), date("to"), list("categories"), list("words").map { it.lowercase(Locale.UK) },
                list("accounts"), o.optBoolean("received"), o.optString("groupBy", "none"))
        }
    }
}
