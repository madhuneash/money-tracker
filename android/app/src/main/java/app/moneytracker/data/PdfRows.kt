package app.moneytracker.data

import android.content.Context
import app.moneytracker.core.PdfWords
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/** Reads a PDF's words and where they sit, in memory only: the library would otherwise use a temporary file. */
object PdfRows {
    private const val MAX_PAGES = 200
    private const val MAX_GLYPHS = 400_000

    fun read(context: Context, pdf: ByteArray, password: String?): List<PdfWords.Row> {
        PDFBoxResourceLoader.init(context)
        val glyphs = mutableListOf<PdfWords.Glyph>()
        app.moneytracker.core.PdfSize.check(pdf)
        PDDocument.load(pdf, password ?: "", null, null, MemoryUsageSetting.setupMainMemoryOnly()).use { document ->
            require(document.numberOfPages <= MAX_PAGES) { "This PDF has more than $MAX_PAGES pages." }
            val stripper = object : PDFTextStripper() {
                override fun writeString(chunk: String, at: List<TextPosition>) {
                    for (p in at) {
                        if (p.unicode.isNullOrBlank()) continue
                        require(glyphs.size < MAX_GLYPHS) { "This PDF is too long." }
                        val x = p.xDirAdj.toDouble()
                        glyphs += PdfWords.Glyph(currentPageNo, x, x + p.widthDirAdj, p.yDirAdj.toDouble(), maxOf(4.0, p.heightDir.toDouble()), p.unicode)
                    }
                }
            }
            stripper.sortByPosition = true
            stripper.getText(document)
        }
        return PdfWords.rows(glyphs)
    }
}
