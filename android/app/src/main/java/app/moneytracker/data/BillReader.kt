package app.moneytracker.data

import android.content.Context
import android.net.Uri
import app.moneytracker.core.BillDraft
import app.moneytracker.core.Bills
import app.moneytracker.core.TextLine
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Reads a bill photo on this phone with ML Kit's built-in text model: nothing is sent anywhere, and
 * the photo is read from Android's picker into memory only. It is never copied or kept.
 * Call from a background thread.
 */
class BillReader(private val context: Context) {
    fun read(uri: Uri): BillDraft {
        // Decodes the picture (turned the right way up) straight from the picker's one-time access.
        val image = InputImage.fromFilePath(context, uri)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = Tasks.await(recognizer.process(image))
            val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                line.boundingBox?.let { box -> TextLine(box.top, box.left, line.text) }
            }
            if (lines.isEmpty()) throw IllegalArgumentException("No text found. Try a flatter, brighter photo.")
            return Bills.parse(Bills.level(lines)) // a curled or tilted bill: prices lined up with their names first
        } finally {
            recognizer.close()
        }
    }

    /** A receipt copied as text, for example from a shop's website. */
    fun fromText(text: String): BillDraft = Bills.fromText(text)
}
