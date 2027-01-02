package app.moneytracker.core

import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Refuses a PDF made to keep the phone busy or fill its memory: a small file can unpack to gigabytes. What its
 * compressed parts unpack to is counted first, which is quick and keeps nothing. The laptop does the same, with more room.
 * (A locked PDF's parts cannot be looked into without its password.)
 */
object PdfSize {
    /** One part: a page scanned in colour is about 30 MB. */
    private const val MOST_PART = 100L shl 20
    private const val MOST = 400L shl 20

    fun check(pdf: ByteArray, mostPart: Long = MOST_PART, most: Long = MOST) {
        val out = ByteArray(64 * 1024)
        var all = 0L
        val inflater = Inflater()
        try {
            var at = next(pdf, 0)
            while (at >= 0) {
                inflater.reset()
                inflater.setInput(pdf, at, pdf.size - at)
                var part = 0L
                try {
                    while (true) {
                        val n = inflater.inflate(out)
                        if (n <= 0) break
                        part += n; all += n
                        if (part > mostPart || all > most) throw Unreadable("This PDF unpacks to far more than a statement or a bill holds, so it was not read.")
                    }
                    at += inflater.bytesRead.toInt()
                } catch (_: DataFormatException) { } // Not compressed this way, or damaged: the reader decides.
                at = next(pdf, at)
            }
        } finally { inflater.end() }
    }

    /** Where the contents of the next "stream" start, or -1. */
    private fun next(b: ByteArray, from: Int): Int {
        for (i in from until b.size - 8) {
            if (WORD.indices.any { b[i + it] != WORD[it] }) continue
            if (b[i + 6] == '\n'.code.toByte()) return i + 7
            if (b[i + 6] == '\r'.code.toByte()) return if (b[i + 7] == '\n'.code.toByte()) i + 8 else i + 7
        }
        return -1
    }
    private val WORD = "stream".toByteArray()
}
