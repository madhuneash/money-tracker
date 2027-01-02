package app.moneytracker.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.moneytracker.Session
import app.moneytracker.core.AnyStatement
import app.moneytracker.core.Country
import app.moneytracker.core.Csv
import app.moneytracker.core.FileKind
import app.moneytracker.core.Opened
import app.moneytracker.core.Row
import app.moneytracker.core.Statements
import app.moneytracker.core.Unreadable
import app.moneytracker.core.maskFile
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlin.math.abs

/**
 * Reads a statement you picked, entirely in memory. The file is never copied, cached or kept, and the
 * app keeps no permission to open it again. Only the transactions read from it are stored: the file,
 * its password, and the name, address and account number printed on it are dropped once it is read.
 */
class Importer(private val context: Context) {
    /** [needsPassword]: the statement is locked (or the password given did not open it); ask and try again. */
    data class Result(val name: String, val account: String?, val read: Int, val added: Int, val error: String?,
                      val needsPassword: Boolean = false, val country: Country? = null,
                      /** Found, but the statement prints no balances: ask for them. */
                      val needsBalances: Boolean = false,
                      /** The first statement of its kind: show this and ask before importing. */
                      val learn: Learn? = null,
                      /** What was added can be taken out again with this import's number. */
                      val importId: Long? = null)

    /** The last Shape worked out, so the model is not asked again once you have named the account. */
    private var worked: String? = null

    /** What a statement of a new kind was read as. [remember]: its layout can be known again. */
    data class Learn(val account: String, val country: Country, val card: Boolean, val rows: List<Row>, val remember: Boolean)

    /** Your answer to [Learn]. [auto]: import the next ones like it without asking. */
    data class Answer(val account: String, val country: Country, val auto: Boolean)

    /**
     * A statement goes to its bank's country, whichever country is on screen; a CSV goes to the one on
     * screen. [password] opens a locked statement and is used for this read only.
     */
    fun import(session: Session, uri: Uri, csvAccount: String?, password: String? = null,
               typed: Pair<Long, Long>? = null, answer: Answer? = null): Result {
        val name = displayName(uri)
        var bytes: ByteArray? = null
        return try {
            bytes = read(uri)
            if (isPdf(bytes)) {
                val pdf = bytes
                val text = text(pdf, markPaidIn = false, password)
                if (text.isBlank()) throw Unreadable("No text found. This PDF may be a scanned image.")
                val opened = Opened.open(text, { text(pdf, markPaidIn = true, password) }, { PdfRows.read(context, pdf, password) }, typed,
                    shapes = listOfNotNull(worked) + session.countriesInUse().flatMap { c -> session.withRepo(c) { it.shapes() } }, helper = session.cloud.layouts())
                opened.found?.shape?.takeIf { it.isNotEmpty() }?.let { worked = it }
                val statement = opened.known ?: return learned(session, name, opened.found!!, answer)
                val added = session.withRepo(statement.country) { r ->
                    statement.opening?.let { o -> statement.rows.minOfOrNull { it.date }?.let { r.opening(statement.account, it, o) } }
                    r.add(statement.account, statement.rows, "statement")
                }
                Result(name, statement.account, statement.rows.size, added, null, country = statement.country)
            } else {
                val account = csvAccount ?: throw Unreadable("Choose which account this CSV is from.")
                val repo = session.repo ?: throw Unreadable("The app is locked.")
                val rows = Csv.parse(String(bytes, Charsets.UTF_8))
                Result(name, account, rows.size, repo.add(account, rows, "csv"), null, country = repo.country)
            }
        } catch (e: AnyStatement.NeedsBalances) {
            Result(name, null, e.rows, 0, e.message, needsBalances = true)
        } catch (e: Unreadable) {
            Result(name, null, 0, 0, e.message)
        } catch (e: InvalidPasswordException) {
            Result(name, null, 0, 0, if (password.isNullOrEmpty()) "This statement has a password."
                else "That password did not open it.", needsPassword = true)
        } catch (e: SecurityException) {
            Result(name, null, 0, 0, "This file can no longer be read. Share or choose it again.")
        } catch (e: java.io.IOException) {
            Result(name, null, 0, 0, "This file is empty or could not be read.")
        } catch (e: IllegalArgumentException) {
            Result(name, null, 0, 0, e.message ?: "This file could not be read.")
        } catch (e: java.time.DateTimeException) {
            Result(name, null, 0, 0, "A date in this file does not exist, such as 31 February. Nothing was imported.")
        } finally {
            bytes?.fill(0) // the statement does not linger in memory either
        }
    }

    /** The first statement of its kind is shown to be named; the answer comes back here with the file, read and proved again. */
    private fun learned(session: Session, name: String, f: AnyStatement.Found, answer: Answer?): Result {
        val known = session.countriesInUse().firstNotNullOfOrNull { c -> session.withRepo(c) { it.layout(f.key) }?.let { c to it } }
        val account = answer?.account ?: known?.second?.account ?: f.suggestedAccount
        val country = answer?.country ?: known?.first ?: f.country
        if (answer == null && known?.second?.auto != true)
            return Result(name, null, f.rows.size, 0, null, learn = Learn(account, country, f.card, f.rows, f.known))
        return session.withRepo(country) { r ->
            if (answer != null) r.saveLayout(f.key, account, answer.auto && f.known, f.shape)
            f.opening?.let { o -> r.opening(account, f.rows.minOf { it.date }, o) }
            val added = r.add(account, f.rows, "statement")
            Result(name, account, f.rows.size, added, null, country = country, importId = if (added > 0) r.lastImport() else null)
        }
    }

    /** Whether a PDF is a statement, or all but one: no model may see it. One that cannot be checked counts as one. */
    fun mayBeStatement(uri: Uri, password: String?): Boolean {
        val pdf = read(uri)
        try {
            val text = text(pdf, markPaidIn = false, password)
            if (text.isBlank()) return false // only a picture: its words are checked instead
            Opened.open(text, { text(pdf, markPaidIn = true, password) }, { PdfRows.read(context, pdf, password) }, null)
            return true
        } catch (e: AnyStatement.NeedsBalances) {
            return true
        } catch (e: IllegalArgumentException) {
            return false
        } catch (e: Exception) {
            return true
        } finally {
            pdf.fill(0)
        }
    }

    /** Whether a PDF is a bill or a statement, by its own figures. Throws InvalidPasswordException when it is locked. */
    fun kind(uri: Uri, password: String?): FileKind {
        val pdf = read(uri)
        try {
            if (!isPdf(pdf)) return FileKind.UNSURE
            val text = text(pdf, markPaidIn = false, password)
            // Only a picture: statements are not read from pictures, so it is a bill or nothing known.
            if (text.isBlank()) return FileKind.of(false, BillReader(context).readPdf(uri, password).all(FileKind::proved))
            return FileKind.ofPdf(text, { text(pdf, markPaidIn = true, password) }, { PdfRows.read(context, pdf, password) })
        } finally {
            pdf.fill(0)
        }
    }

    fun isPdfUri(uri: Uri): Boolean = context.contentResolver.getType(uri) == "application/pdf" ||
        displayName(uri).lowercase().endsWith(".pdf")

    internal fun read(uri: Uri): ByteArray {
        context.contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "This file could not be opened." }
            val bytes = input.readNBytesCompat(MAX + 1)
            if (bytes.size > MAX) throw Unreadable("This file is larger than 15 MB.")
            return bytes
        }
    }

    private fun displayName(uri: Uri): String = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }?.let(::maskFile) ?: "file"

    internal fun isPdf(b: ByteArray) = b.size > 4 && String(b, 0, minOf(b.size, 1024), Charsets.ISO_8859_1).contains("%PDF-")

    /** Like the laptop: with [markPaidIn], amounts printed under "Paid in" are followed by a marker. */
    private fun text(pdf: ByteArray, markPaidIn: Boolean, password: String?): String {
        PDFBoxResourceLoader.init(context)
        // Main memory only: PDFBox would otherwise spill large files to a temporary file.
        app.moneytracker.core.PdfSize.check(pdf)
        PDDocument.load(pdf, password ?: "", null, null, MemoryUsageSetting.setupMainMemoryOnly()).use { document ->
            val stripper = if (markPaidIn) PaidInStripper() else PDFTextStripper()
            stripper.sortByPosition = true
            return stripper.getText(document)
        }
    }

    private class PaidInStripper : PDFTextStripper() {
        private var out = -1f; private var inn = -1f; private var balance = -1f; private var paidX = 0f; private var paidY = -1f

        override fun writeString(chunk: String, at: List<TextPosition>) {
            val word = StringBuilder()
            var start = 0f
            var end = 0f
            for (p in at) {
                if (p.unicode.isBlank()) {
                    endWord(word, start, end, at[0].yDirAdj)
                    super.writeString(p.unicode)
                    continue
                }
                if (word.isEmpty()) start = p.xDirAdj
                end = p.xDirAdj + p.widthDirAdj
                word.append(p.unicode)
            }
            endWord(word, start, end, at[0].yDirAdj)
        }

        private fun endWord(text: StringBuilder, start: Float, end: Float, y: Float) {
            if (text.isEmpty()) return
            val w = text.toString()
            text.setLength(0)
            if (w == "Paid") { paidX = start; paidY = y }
            if (w.endsWith("out") && abs(y - paidY) < 3) out = (paidX + end) / 2
            if (w.endsWith("in") && abs(y - paidY) < 3) inn = (paidX + end) / 2
            if (w.endsWith("Balance") && abs(y - paidY) < 3) balance = (start + end) / 2
            super.writeString(w)
            val centre = (start + end) / 2
            if (out >= 0 && inn > out && balance > inn && w.matches(Regex("[\\d,]+\\.\\d\\d")) &&
                centre > (out + inn) / 2 && centre < (inn + balance) / 2) super.writeString(Statements.PAID_IN)
        }
    }

    private companion object {
        const val MAX = 15 * 1024 * 1024
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    buffer.fill(0)
    return out.toByteArray()
}
