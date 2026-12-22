package app.moneytracker

import app.moneytracker.data.Shared.Companion.kind
import app.moneytracker.data.Shared.Kind.*
import org.junit.Assert.assertEquals
import org.junit.Test

/** Other apps describe the files they share in their own ways. */
class SharedTest {
    @Test fun kinds() {
        assertEquals(PDF, kind("application/pdf", "file"))
        assertEquals("a vague type gives way to the name", PDF, kind("application/octet-stream", "Invoice.PDF"))
        assertEquals("then to the type of the share", PDF, kind(null, "file", "application/pdf"))
        assertEquals(PHOTO, kind("image/jpeg", "IMG_1"))
        assertEquals(CSV, kind("text/csv; charset=utf-8", "export"))
        assertEquals("spreadsheets' name for a CSV", CSV, kind("application/vnd.ms-excel", "export.csv"))
        assertEquals(OTHER, kind("video/mp4", "clip.mp4", "*/*"))
    }
}
