package app.moneytracker

import app.moneytracker.core.Backup
import app.moneytracker.core.Words
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    private val contents = Backup.Contents(1_700_000_000_000, 7, ByteArray(32) { it.toByte() },
        mapOf("uk" to ByteArray(5000) { (it % 251).toByte() }, "in" to byteArrayOf(1, 2, 3)), mapOf("mode" to "dark"))

    @Test fun comesBackTheSame() {
        val b = Backup.open(Backup.seal(contents, "caf\u00e9 au lait 1"), "cafe\u0301 au lait 1") // é typed two ways
        assertEquals(contents.made, b.made); assertEquals(7, b.databaseVersion); assertArrayEquals(contents.key, b.key)
        assertEquals(listOf("uk", "in"), b.databases.keys.toList())
        assertArrayEquals(contents.databases["uk"], b.databases["uk"]); assertEquals("dark", b.look["mode"])
    }

    @Test fun refusesAWrongPasswordDamageAndOtherFiles() {
        val file = Backup.seal(contents, "correct horse 7")
        assertThrows(Backup.WrongPassword::class.java) { Backup.open(file, "correct horse 8") }
        assertThrows(Backup.WrongPassword::class.java) { Backup.open(file.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }, "correct horse 7") }
        assertThrows(Backup.NotABackup::class.java) { Backup.open("hello".toByteArray(), "correct horse 7") }
        assertFalse("different each time", file.contentEquals(Backup.seal(contents, "correct horse 7")))
    }

    @Test fun weakPasswordsAreRefused() {
        for (p in listOf("short1", "1234567890", "aaaaaaaaaaaa")) assertNotNull(p, Backup.problem(p))
        assertNull(Backup.problem("correct horse 7"))
    }

    @Test fun codesBecomePlainWords() {
        assertEquals("This phone's key isn't ready. Settings, then Security", Words.plain("This phone&#39;s key isn&apos;t ready.<br>Settings &rarr; <b>Security</b>"))
        assertEquals("It's busy. Try again", Words.plain("It\\'s busy.\\nTry again"))
        assertEquals("Settings, then Lock", Words.plain("Settings &#x2192; Lock"))
        assertEquals("5 < 6 & fine", Words.plain("5 < 6 & fine"))
    }
}
