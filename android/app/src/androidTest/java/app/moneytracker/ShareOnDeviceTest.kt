package app.moneytracker

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.data.Repository
import app.moneytracker.data.Shared
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Files sent with another app's Share button, with invented data: what a share holds, telling a bill from a statement, and asking when unsure. */
@RunWith(AndroidJUnit4::class)
class ShareOnDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val context = tools.targetContext
    private val app = context.applicationContext as MoneyTrackerApp
    private val made = mutableListOf<Uri>()

    @Before fun clean() = reset()
    @After fun tidy() { made.forEach { context.contentResolver.delete(it, null, null) }; reset() }

    private fun reset() {
        tools.runOnMainSync { app.session.lock(); app.session.shared = null; app.session.sharedToAsk = emptyList() }
        Repository.delete(context)
        app.session.vault.destroy()
        File(context.filesDir, "test-fail-keys").delete()
    }

    /** A file in the phone's Downloads, as a browser or email app would offer it. */
    private fun download(name: String, type: String, write: (java.io.OutputStream) -> Unit): Uri {
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, type) })!!
        made += uri
        context.contentResolver.openOutputStream(uri)!!.use(write)
        return uri
    }

    private fun pdf(name: String, text: String) = download(name, "application/pdf") { out ->
        val paint = android.graphics.Paint().apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 10f }
        val document = android.graphics.pdf.PdfDocument()
        val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(700, 400, 1).create())
        text.lines().forEachIndexed { n, line -> page.canvas.drawText(line, 24f, 40f + n * 14f, paint) }
        document.finishPage(page); document.writeTo(out); document.close()
    }

    private fun share(uri: Uri, type: String) = Intent(Intent.ACTION_SEND).setClass(context, MainActivity::class.java)
        .setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun there(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun see(text: String) = compose.waitUntil(20_000) { there(text) }
    private fun gone(text: String) = compose.waitUntil(20_000) { !there(text) }
    private fun tap(text: String) = compose.onAllNodesWithText(text).onFirst().performClick()

    @Test fun offeredForBillsAndStatementsOnly() {
        fun offered(action: String, type: String) = context.packageManager.queryIntentActivities(Intent(action).setType(type), 0)
            .any { it.activityInfo.packageName == context.packageName }
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE))
            for (type in listOf("application/pdf", "image/jpeg", "image/*", "text/csv")) assertTrue("$action $type", offered(action, type))
        assertFalse(offered(Intent.ACTION_SEND, "text/plain"))
        assertFalse(offered(Intent.ACTION_SEND, "video/mp4"))
    }

    @Test fun onlyOtherAppsFiles() {
        fun taken(uri: Uri) = Shared.from(context, share(uri, "application/pdf"))!!.files.size
        assertEquals("a path is not taken", 0, taken(Uri.fromFile(File(context.filesDir, "vault"))))
        assertEquals("nor this app's own files", 0, taken(Uri.parse("content://app.moneytracker.capture/capture/x.pdf")))
        assertEquals("nor by naming a user", 0, taken(Uri.parse("content://0%40app.moneytracker.capture/capture/x.pdf")))
        assertEquals(1, taken(Uri.parse("content://example.files/1")))
        assertNull("opening the app is not a share", Shared.from(context, Intent(Intent.ACTION_MAIN)))
        val again = share(Uri.parse("content://example.files/1"), "application/pdf").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertNull("nor is coming back to it from recent apps", Shared.from(context, again))
    }

    /** The + button's camera: a stand-in for the camera app hands back a photo of an invented bill, while the phone is turned. */
    @Test fun billPhotoFromTheAddButton() {
        tools.runOnMainSync { app.session.open(app.session.vault.create("246824".toCharArray())) }
        val asked = java.util.concurrent.atomic.AtomicReference<Uri>()
        val camera = object : android.app.Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): android.app.Instrumentation.ActivityResult? {
                if (intent.action != android.provider.MediaStore.ACTION_IMAGE_CAPTURE) return null
                @Suppress("DEPRECATION") val to = intent.getParcelableExtra<Uri>(android.provider.MediaStore.EXTRA_OUTPUT)!!
                val photo = android.graphics.Bitmap.createBitmap(1000, 1200, android.graphics.Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(photo).apply { drawColor(android.graphics.Color.WHITE) }
                val ink = android.graphics.Paint().apply { textSize = 52f; isAntiAlias = true }
                listOf("Lamp & Candle Co" to "", "Tel 0345 0000 000" to "", "14/11/2026" to "", "Tea Light" to "£4.50", "TOTAL" to "£4.50", "VISA" to "£4.50")
                    .forEachIndexed { i, (left, right) -> canvas.drawText(left, 80f, 140f + i * 110, ink); canvas.drawText(right, 740f, 140f + i * 110, ink) }
                context.contentResolver.openOutputStream(to)!!.use { photo.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
                asked.set(to)
                return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, null)
            }
        }
        tools.addMonitor(camera)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithContentDescription("Add a payment").performClick()
                see("Take bill photo"); tap("Take bill photo")
                compose.waitUntil(10_000) { asked.get() != null }
                compose.waitUntil(30_000) { app.session.entries.isNotEmpty() || app.session.pendingBills.isNotEmpty() }
                assertEquals("lamp & candle co -450", app.session.entries.single().let { "${it.description.lowercase()} ${it.pence}" })
                see("1 bill saved")
                assertEquals("the photo is not kept", 0, File(context.cacheDir, "capture").listFiles().orEmpty().size)
                // The screen is made afresh while the camera is open: its photo is still known.
                val waiting = File(context.cacheDir, "x") to Uri.EMPTY
                scenario.onActivity { app.session.shot = waiting }
                scenario.recreate()
                assertEquals(waiting, app.session.shot)
                app.session.shot = null
            }
        } finally { tools.removeMonitor(camera) }
    }

    @Test fun toldApartAndRead() {
        tools.runOnMainSync { app.session.open(app.session.vault.create("246824".toCharArray())); app.session.lock() }
        val bill = pdf("invoice-example.pdf", """
            Example Shop                                  Invoice
            Invoice date: 4 November 2026
            Description                       Qty    Price     Total
            Desk lamp                         1      £12.50    £12.50
            Blue kettle                       1      £20.00    £20.00
            Grand Total                                        £32.50
            Thank you for shopping at www.exampleshop.co.uk
        """.trimIndent())
        ActivityScenario.launch<MainActivity>(share(bill, "application/pdf")).use { scenario ->
            // Locked: nothing is read until the PIN is typed.
            see("4"); Thread.sleep(1500); assertNotNull(app.session.shared)
            for (d in "246824") tap(d.toString())
            // Known as a bill by its own figures: nothing is asked.
            compose.waitUntil(30_000) { app.session.entries.isNotEmpty() || app.session.pendingBills.isNotEmpty() }
            assertEquals("waiting: ${app.session.pendingBills}", 1, app.session.entries.size)
            assertEquals("exampleshop -3250", app.session.entries.single().let { "${it.description.lowercase()} ${it.pence}" })
            see("1 bill saved")

            // Turning the phone does not read it again.
            scenario.recreate(); see("Accounts"); Thread.sleep(1500)
            assertEquals(1, app.session.entries.size)
            assertFalse(there("What is this file?"))

            // Shared while the app is already open: a statement this time.
            val statement = pdf("november.pdf", """
                Madeup Building Society                      www.madeupsociety.co.uk
                Date         Description                     Money out    Money in     Balance
                1 Nov 2026   Opening balance                                            100.00
                2 Nov 2026   CORNER SHOP                         11.50                   88.50
                3 Nov 2026   SALARY EXAMPLE LTD                             1,000.00   1,088.50
                30 Nov 2026  Closing balance                                          1,088.50
            """.trimIndent())
            scenario.onActivity { it.startActivity(share(statement, "application/pdf")) }
            see("New kind of statement")
            compose.onNode(hasText("Import") and hasClickAction()).performScrollTo(); Thread.sleep(800)
            compose.onNode(hasText("Import") and hasClickAction()).performClick()
            compose.waitUntil(20_000) { app.session.entries.any { it.pence == 100000L } }
            gone("New kind of statement")

            // Neither: asked, and closing the question changes nothing.
            val before = app.session.entries.size
            // A name of its own: the phone renames a second letter.pdf, and a run cut short leaves the first behind.
            val letterName = "letter-${System.nanoTime()}.pdf"
            val letter = pdf(letterName, "Dear customer\nYour visit is on 4 November 2026\nTotal 12.50")
            scenario.onActivity { it.startActivity(share(letter, "application/pdf")) }
            see("What is this file?"); see(letterName); tap("Cancel"); gone(letterName)
            assertEquals(before, app.session.entries.size + app.session.pendingBills.size)

            // A photo can only be a bill; one of nothing adds nothing.
            val photo = download("holiday.png", "image/png") { android.graphics.Bitmap.createBitmap(40, 40, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            scenario.onActivity { it.startActivity(share(photo, "image/png")) }
            see("No bills saved"); assertFalse(there("What is this file?"))
            assertEquals(before, app.session.entries.size + app.session.pendingBills.size)

            // A CSV does not say whose it is: its account is asked.
            val csvName = "export-${System.nanoTime()}.csv"
            val csv = download(csvName, "text/csv") { it.write("not,a,statement\n".toByteArray()) }
            scenario.onActivity { it.startActivity(share(csv, "text/csv")) }
            see("Which account is this CSV from?"); see(csvName)
            tap("Cancel"); gone(csvName)
        }
    }
}
