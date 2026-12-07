package app.moneytracker.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom

/**
 * A bill photo taken with the phone's camera app. Android's camera apps can only hand a photo back
 * by writing it to a file, so it goes in this app's private cache (other apps cannot read it), is
 * read, then overwritten and deleted at once. Anything left by a crash is wiped when the app starts.
 */
object Capture {
    private const val AUTHORITY = "app.moneytracker.capture"

    private fun folder(context: Context) = File(context.cacheDir, "capture").apply { mkdirs() }

    /** A fresh empty file, and the one-time address the camera app may write it through. */
    fun newPhoto(context: Context): Pair<File, Uri> {
        val name = ByteArray(8).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val file = File(folder(context), "bill-$name.jpg")
        return file to FileProvider.getUriForFile(context, AUTHORITY, file)
    }

    /** Overwrites the photo with zeros before deleting it, so it cannot be recovered from the file system. */
    fun wipe(file: File) {
        try {
            if (file.exists()) RandomAccessFile(file, "rws").use { f ->
                val zeros = ByteArray(64 * 1024)
                var left = f.length()
                f.seek(0)
                while (left > 0) {
                    val n = minOf(left, zeros.size.toLong()).toInt()
                    f.write(zeros, 0, n)
                    left -= n
                }
            }
        } catch (e: java.io.IOException) {
            // Deleted below all the same.
        }
        file.delete()
    }

    fun wipeAll(context: Context) {
        folder(context).listFiles()?.forEach(::wipe)
    }
}
