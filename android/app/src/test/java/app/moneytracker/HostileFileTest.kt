package app.moneytracker

import app.moneytracker.core.Csv
import app.moneytracker.core.PdfSize
import app.moneytracker.core.Unreadable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.DeflaterOutputStream

class HostileFileTest {
    @Test fun aDateThatDoesNotExistIsRefused() {
        assertNull(Csv.date("31/02/2026")); assertNull(Csv.date("2026-02-30")); assertNull(Csv.date("29 Feb 2026"))
        assertEquals(LocalDate.of(2024, 2, 29), Csv.date("29/02/24"))
        val e = assertThrows(Unreadable::class.java) { Csv.parse("01/02/2026,A,-1.00\n31/02/2026,B,-1.00\n01/03/2026,C,-1.00\n") }
        assertEquals("Row 2: unrecognised date.", e.message)
    }

    @Test fun aWrongYearIsRefusedByRow() {
        for (day in listOf("01/03/1900", "01/03/2099")) {
            val e = assertThrows(Unreadable::class.java) { Csv.parse("01/02/2026,A,-1.00\n$day,B,-1.00\n") }
            assertEquals("Row 2: the year in $day looks wrong.", e.message)
        }
        assertEquals(1, Csv.parse("${LocalDate.now().plusDays(3)},PENDING,-1.00\n").size)
    }

    @Test fun aPdfThatUnpacksToTooMuchIsNotRead() {
        val packed = ByteArrayOutputStream().also { o -> DeflaterOutputStream(o).use { it.write(ByteArray(3_000_000)) } }.toByteArray()
        val pdf = "%PDF-1.4\n1 0 obj\n<<>>\nstream\r\n".toByteArray() + packed + "\nendstream\nendobj\n".toByteArray()
        PdfSize.check(pdf, 4_000_000, 10_000_000)
        assertTrue(assertThrows(Unreadable::class.java) { PdfSize.check(pdf, 2_000_000, 10_000_000) }.message!!.contains("unpacks"))
        PdfSize.check(pdf + pdf, 4_000_000, 7_000_000)
        assertThrows(Unreadable::class.java) { PdfSize.check(pdf + pdf, 4_000_000, 5_000_000) }
        PdfSize.check("stream\nnot packed endstream stream\n".toByteArray())
        PdfSize.check(ByteArray(3))
    }
}
