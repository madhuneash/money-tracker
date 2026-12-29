package app.moneytracker.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import app.moneytracker.core.BillDraft
import app.moneytracker.core.Bills
import app.moneytracker.core.FileKind
import app.moneytracker.core.Invoice
import app.moneytracker.core.PdfWords
import app.moneytracker.core.TextLine
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Reads a bill photo on this phone with ML Kit's built-in text model: this class sends nothing anywhere, and
 * the photo is read from Android's picker into memory only. It is never copied or kept. When the reading falls
 * short, [pictures] and [seen] let a cloud model you turned on (Cloud.bill) or a paired laptop (LaptopLink.readBill) try.
 * Call from a background thread.
 */
class BillReader(private val context: Context) {
    /** The words made out on the last bill read, one row each. */
    var seen: List<String> = emptyList()
        private set

    /** The bill as up to three JPEG pictures of a readable size, with nothing else from the file, such as where it was taken. */
    fun pictures(uri: Uri, pdf: Boolean, password: String?): List<ByteArray> {
        if (!pdf) {
            val source = android.graphics.ImageDecoder.createSource(context.contentResolver, uri)
            return listOf(jpeg(android.graphics.ImageDecoder.decodeBitmap(source) { d, info, _ ->
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > LONGEST) d.setTargetSize((info.size.width.toLong() * LONGEST / longest).toInt().coerceAtLeast(1), (info.size.height.toLong() * LONGEST / longest).toInt().coerceAtLeast(1))
            }))
        }
        if (!password.isNullOrEmpty()) return emptyList() // Android cannot draw a locked PDF
        val out = mutableListOf<ByteArray>()
        context.contentResolver.openFileDescriptor(uri, "r").use { file ->
            requireNotNull(file) { "This file could not be opened." }
            PdfRenderer(file).use { doc ->
                if (doc.pageCount > 3) return emptyList()
                for (n in 0 until doc.pageCount) doc.openPage(n).use { page ->
                    val scale = LONGEST.toFloat() / maxOf(page.width, page.height, 1)
                    val picture = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    picture.eraseColor(android.graphics.Color.WHITE)
                    page.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    out += jpeg(picture)
                }
            }
        }
        return out
    }

    private fun jpeg(picture: Bitmap): ByteArray = java.io.ByteArrayOutputStream().also {
        picture.compress(Bitmap.CompressFormat.JPEG, 88, it)
        picture.recycle()
    }.toByteArray()

    fun read(uri: Uri): BillDraft {
        seen = emptyList()
        // Decodes the picture (turned the right way up) straight from the picker's one-time access.
        val image = InputImage.fromFilePath(context, uri)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val text = Tasks.await(recognizer.process(image))
            val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                line.boundingBox?.let { box -> TextLine(box.top, box.left, line.text) }
            }
            seen = lines.map { it.text } + rows(boxes(text))
            if (lines.isEmpty()) throw IllegalArgumentException("No text found. Try a flatter, brighter photo.")
            // A curled or tilted bill: prices lined up with their names first.
            return Invoice.better(Bills.parse(Bills.level(lines)), boxes(text))
        } finally {
            recognizer.close()
        }
    }

    /**
     * The bills in a PDF, read in memory. One that is only a picture (a scan) is drawn page by page and read
     * like a photo. Throws InvalidPasswordException when it is locked and [password] does not open it.
     */
    fun readPdf(uri: Uri, password: String?): List<BillDraft> {
        seen = emptyList()
        val importer = Importer(context)
        val bytes = importer.read(uri)
        try {
            require(importer.isPdf(bytes)) { "This file is not a PDF." }
            val rows = PdfRows.read(context, bytes, password)
            seen = rows.map { r -> r.words.joinToString(" ") { it.text } }
            return if (rows.isNotEmpty()) Invoice.bills(rows) else scanned(uri)
        } finally {
            bytes.fill(0)
        }
    }

    private fun rows(words: List<PdfWords.Box>) = PdfWords.placed(words).map { r -> r.words.joinToString(" ") { it.text } }

    /** Each word with its place, [top] dots further down when pages follow one another. */
    private fun boxes(text: com.google.mlkit.vision.text.Text, top: Int = 0): List<PdfWords.Box> =
        text.textBlocks.flatMap { it.lines }.flatMap { it.elements }.mapNotNull { e ->
            e.boundingBox?.let { PdfWords.Box(it.left.toDouble(), it.right.toDouble(), (top + it.top).toDouble(), (top + it.bottom).toDouble(), e.text) }
        }

    private fun scanned(uri: Uri): List<BillDraft> {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val lines = mutableListOf<TextLine>()
            val words = mutableListOf<PdfWords.Box>()
            val sheets = mutableListOf<PdfWords.Row>()
            var pages = 0
            context.contentResolver.openFileDescriptor(uri, "r").use { file ->
                requireNotNull(file) { "This file could not be opened." }
                PdfRenderer(file).use { pdf ->
                    var top = 0
                    for (n in 0 until minOf(pdf.pageCount, 10)) pdf.openPage(n).use { page ->
                        val wide = 1600
                        val picture = Bitmap.createBitmap(wide, (wide.toLong() * page.height / page.width).toInt().coerceIn(1, 6000), Bitmap.Config.ARGB_8888)
                        picture.eraseColor(android.graphics.Color.WHITE)
                        page.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(picture, 0)))
                        pages = pdf.pageCount
                        sheets += PdfWords.placed(boxes(text)).map { it.copy(page = n + 1) }
                        if (n < 3) words += boxes(text, top)
                        if (n < 3) for (block in text.textBlocks) for (line in block.lines)
                            line.boundingBox?.let { lines += TextLine(top + it.top, it.left, line.text) }
                        top += picture.height
                        picture.recycle()
                    }
                }
            }
            seen = lines.map { it.text } + sheets.map { r -> r.words.joinToString(" ") { it.text } }
            require(lines.isNotEmpty()) { "No text found in this PDF." }
            // A scan of several bills is taken page by page only if every bill adds up.
            if (pages in 2..10 && sheets.isNotEmpty()) Invoice.bills(sheets).let { if (it.all(FileKind::proved)) return it }
            return listOf(Invoice.better(Bills.parse(Bills.level(lines)), words))
        } finally {
            recognizer.close()
        }
    }

    /** A receipt copied as text, for example from a shop's website. */
    fun fromText(text: String): BillDraft = Bills.fromText(text)

    companion object {
        private const val LONGEST = 1800

        /** The whole picture, then its halves, so small print is large enough for a model to read. */
        fun views(jpeg: ByteArray): List<ByteArray> {
            val whole = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return listOf(jpeg)
            val (w, h) = whole.width to whole.height
            if (maxOf(w, h) < 900) return listOf(jpeg)
            fun part(x: Int, y: Int, wide: Int, high: Int) = Bitmap.createBitmap(whole, x, y, wide, high).let { b ->
                java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray() }
            return listOf(jpeg) + if (h >= w) listOf(part(0, 0, w, h * 55 / 100), part(0, h * 45 / 100, w, h - h * 45 / 100))
                else listOf(part(0, 0, w * 60 / 100, h), part(w * 40 / 100, 0, w - w * 40 / 100, h))
        }
    }
}
