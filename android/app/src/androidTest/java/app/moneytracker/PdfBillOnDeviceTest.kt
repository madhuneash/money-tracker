package app.moneytracker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.data.BillReader
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** Real PDF files, made here from invented bills, read through the phone's own PDF library. */
class PdfBillOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private val order = """
        Exampleshop order confirmation              www.exampleshop.co.uk
        Ordered on 9 March 2026
        Item                       Qty        Total
        Desk lamp                    1       £20.00
        Wool socks                   2       £10.00
        Order total                          £30.00
    """.trimIndent()

    private fun pdf(text: String, picture: Boolean): Uri {
        val paint = Paint().apply { typeface = Typeface.MONOSPACE; textSize = 10f; color = Color.BLACK; isAntiAlias = true }
        fun draw(c: Canvas) = text.lines().forEachIndexed { n, line -> c.drawText(line, 24f, 40f + n * 18f, paint) }
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(480, 340, 1).create())
        if (picture) {
            // A scan: the page holds a picture of the bill and no text at all.
            val scan = Bitmap.createBitmap(480 * 4, 340 * 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            Canvas(scan).apply { scale(4f, 4f) }.let(::draw)
            page.canvas.drawBitmap(scan, null, android.graphics.Rect(0, 0, 480, 340), null)
        } else draw(page.canvas)
        document.finishPage(page)
        val file = File(context.cacheDir, "bill-test.pdf")
        file.outputStream().use(document::writeTo)
        document.close()
        return Uri.fromFile(file)
    }

    /** An order page saved as a picture: no table, and postage given back before the grand total. */
    private val page = """
        Order placed 15 February 2026    Order No. 000-0000000
        A PERSON                 Item(s) Subtotal:      £41.67
        6                        Postage & Packing:      £3.00
        MADEUP ROAD              Estimated VAT:          £8.93
        EXAMPLETOWN              Total:                 £53.60
                                 Promotion Applied:     -£3.60
                                 Grand Total:           £50.00

              Example Kettle
              Sold by: Amazon.co.uk
              £20.00
              Example Toaster
              Sold by: Amazon.co.uk
              £30.00
    """.trimIndent()

    @Test fun readsAnOrderPageThatIsAPicture() {
        try {
            val b = BillReader(context).readPdf(pdf(page, picture = true), null).single()
            assertEquals("Amazon 2026-02-15 5000", "${b.shop} ${b.date} ${b.total}")
            assertEquals("Example Kettle 2000, Example Toaster 3000", b.items.joinToString { "${it.name} ${it.pence}" })
        } finally {
            File(context.cacheDir, "bill-test.pdf").delete()
        }
    }

    @Test fun readsTextAndScannedBills() {
        try {
            val b = BillReader(context).readPdf(pdf(order, picture = false), null).single()
            assertEquals("Exampleshop 2026-03-09 3000", "${b.shop} ${b.date} ${b.total}")
            assertEquals("1 Desk lamp 2000, 2 Wool socks 1000", b.items.joinToString { "${it.quantity} ${it.name} ${it.pence}" })
            val scan = BillReader(context).readPdf(pdf(order, picture = true), null).single()
            assertEquals("2026-03-09 3000", "${scan.date} ${scan.total}")
            assertEquals(2, scan.items.size)
        } finally {
            File(context.cacheDir, "bill-test.pdf").delete()
        }
    }
}
