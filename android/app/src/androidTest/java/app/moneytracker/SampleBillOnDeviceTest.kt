package app.moneytracker

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.TextLine
import app.moneytracker.data.BillReader
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Reads a real bill photo with the phone's reader, only when one has been put on the emulator for the
 * purpose (adb push photo.jpg /data/local/tmp/bill-sample.jpg); skipped otherwise, so no real bill is
 * ever part of the project. Prints what was read to the log (tag BillSample) and deletes its copy.
 */
@RunWith(AndroidJUnit4::class)
class SampleBillOnDeviceTest {
    @Test fun readSample() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val bytes = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/bill-sample.jpg")
            .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes() } }
        assumeTrue("no sample photo on the device", bytes.size > 1000)
        val file = File(context.cacheDir, "bill-sample.jpg").apply { writeBytes(bytes) }
        try {
            val image = InputImage.fromFilePath(context, Uri.fromFile(file))
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val text = Tasks.await(recognizer.process(image))
            recognizer.close()
            val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { l -> l.boundingBox?.let { TextLine(it.top, it.left, l.text) } }
            Log.i("BillSample", "size ${image.width}x${image.height}")
            for (l in lines.sortedBy { it.y }) Log.i("BillSample", "line\t${l.y}\t${l.x}\t${l.text}")
            for (e in text.textBlocks.flatMap { it.lines }.flatMap { it.elements }) e.boundingBox?.let { Log.i("BillSample", "word\t${it.left}\t${it.right}\t${it.top}\t${it.bottom}\t${e.text}") }
            val draft = BillReader(context).read(Uri.fromFile(file))
            Log.i("BillSample", "shop=${draft.shop} date=${draft.date} total=${draft.total} tender=${draft.tender} gift=${draft.gift} items=${draft.items.size} sum=${draft.sum}")
            for (i in draft.items) Log.i("BillSample", "item\t${i.name}\tx${i.quantity}\t${i.pence}\tsaved ${i.saved}")
        } finally {
            file.delete()
        }
    }
}
