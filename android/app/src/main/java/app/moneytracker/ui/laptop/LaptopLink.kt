package app.moneytracker.ui.laptop

import org.json.JSONObject
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * The only network code in the app besides data/Https.kt, which is unused until you add a cloud key. It talks to your laptop's phone link over TLS 1.3 and trusts
 * exactly one certificate: the one you checked when pairing. Only private network addresses are allowed.
 * What is sent: this phone's payments, categories, budgets, bill items and gift card changes, to sync; and a picture of
 * a bill this phone could not read, for the laptop's model to try. The laptop does not keep that picture.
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

    /** A bill this phone could not finish, read by the laptop's model and checked there. The laptop refuses statements. */
    fun readBill(pictures: List<ByteArray>, seen: List<String>): app.moneytracker.core.BillDraft {
        val body = JSONObject()
            .put("pictures", org.json.JSONArray(pictures.map { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }))
            .put("seen", org.json.JSONArray(seen.take(400).map { it.take(200) }))
        return draft(JSONObject(post("/bill", body)).getJSONObject("bill"))
    }

    private fun post(path: String, body: JSONObject): String {
        val conn = open(path)
        try {
            conn.requestMethod = "POST"
            if (path == "/bill") conn.readTimeout = 200_000 // the model looks at each part of the picture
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
            readTimeout = 75_000 // a first sync of many payments can take a while
            useCaches = false
        }
    }

    companion object {
        /** The laptop's answer, held to what a bill can be. */
        fun draft(b: JSONObject): app.moneytracker.core.BillDraft {
            val list = b.getJSONArray("items")
            val items = (0 until minOf(list.length(), 100)).map { list.getJSONObject(it) }.map {
                app.moneytracker.core.BillItem(it.getString("name").take(60), it.optInt("quantity", 1).coerceIn(1, 99), it.getLong("pence").coerceIn(0, 99_999_999), it.optLong("saved").coerceAtLeast(0))
            }
            val total = b.getLong("total").coerceIn(0, 99_999_999)
            return app.moneytracker.core.BillDraft(b.optString("shop").take(40), b.optString("date").takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty(), total,
                b.optString("tender").takeIf { it in listOf("card", "cash", "gift") }.orEmpty(), items, b.optLong("gift").coerceIn(0, total),
                readBy = "the laptop's model", unsure = b.optString("unsure").take(300))
        }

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
