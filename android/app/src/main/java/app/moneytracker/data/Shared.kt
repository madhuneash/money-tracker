package app.moneytracker.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat

/**
 * Files sent here with another app's Share button. Nothing is read until the app is unlocked and its
 * contents show what they are, or you have said. Android lets this app read them only while its screen is open; no copy is made.
 */
class Shared(val files: List<File>, /** More were sent than are taken at once. */ val leftOut: Int = 0) {
    enum class Kind { PDF, PHOTO, CSV, OTHER }

    /** [password]: what opened a locked PDF, so it is asked for once. */
    class File(val uri: Uri, val name: String, val kind: Kind, val password: String? = null)

    /** Files that can be a bill, and files that can be a bank statement; a PDF can be either. */
    val bills: List<File> get() = files.filter { it.kind == Kind.PDF || it.kind == Kind.PHOTO }
    val statements: List<File> get() = files.filter { it.kind == Kind.PDF || it.kind == Kind.CSV }

    /** Shared again before the first was dealt with: both. */
    operator fun plus(more: Shared) = Shared((files + more.files).distinctBy { it.uri }, leftOut + more.leftOut)

    companion object {
        const val MOST = 20

        /** What [intent] shares, or null when it is not a share. */
        fun from(context: Context, intent: Intent?): Shared? {
            if (intent == null || intent.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return null
            // Opened again from the recent apps list: the same share, long since answered.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            val sent = if (intent.action == Intent.ACTION_SEND) listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                else IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            val clip = intent.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
            // Only what another app offers: never a path, or this app's own files named by someone else.
            val uris = sent.ifEmpty { clip }.filterNotNull().distinct()
                .filter { it.scheme == "content" && it.authority?.substringAfterLast('@')?.startsWith(context.packageName) == false }
            val files = uris.take(MOST).map { uri ->
                val name = runCatching { context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "file"
                File(uri, name, kind(runCatching { context.contentResolver.getType(uri) }.getOrNull(), name, intent.type))
            }
            return Shared(files, uris.size - files.size)
        }

        /** By the type its app gives, then its name, then the type of the whole share. */
        fun kind(type: String?, name: String, shareType: String? = null): Kind {
            fun of(t: String?) = when (t?.lowercase()?.substringBefore(';')?.trim()) {
                null, "" -> Kind.OTHER
                "application/pdf", "application/x-pdf" -> Kind.PDF
                "text/csv", "text/comma-separated-values", "application/csv", "text/tab-separated-values" -> Kind.CSV
                else -> if (t.startsWith("image/", ignoreCase = true)) Kind.PHOTO else Kind.OTHER
            }
            val byName = when (name.substringAfterLast('.', "").lowercase()) {
                "pdf" -> Kind.PDF
                "csv", "tsv" -> Kind.CSV
                "jpg", "jpeg", "png", "webp", "heic", "heif" -> Kind.PHOTO
                else -> Kind.OTHER
            }
            return listOf(of(type), byName, of(shareType)).firstOrNull { it != Kind.OTHER } ?: Kind.OTHER
        }
    }
}
