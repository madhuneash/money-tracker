package app.moneytracker.data

import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The connection to a cloud service, used only after you add your own key and turn a use on. The addresses are fixed
 * in Provider; the service must prove who it is with a certificate Android trusts, and a redirect is not followed.
 */
object Https {
    fun post(address: String, headers: Map<String, String>, body: String?, seconds: Int, line: ((String) -> Unit)? = null): Pair<Int, String> {
        val conn = URL(address).openConnection() as HttpsURLConnection // never plain http
        var whole = false
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10_000
            conn.readTimeout = seconds * 1000
            conn.useCaches = false
            // Packed replies can be held back until there is enough to unpack; the words are wanted as they are written.
            if (line != null) conn.setRequestProperty("Accept-Encoding", "identity")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = conn.responseCode
            if (line != null && status == 200 && conn.contentType.orEmpty().startsWith("text/event-stream")) {
                conn.inputStream.bufferedReader().forEachLine(line)
                whole = true
                return status to ""
            }
            return status to ((if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() } ?: "")
        } finally {
            if (!whole) conn.disconnect() // one read to its end is kept, so the next step need not connect again
        }
    }
}
