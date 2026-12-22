package app.moneytracker.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Everything on the phone in one locked file, for moving to another phone.
 *
 * File: MAGIC, salt (16), iv (12), then AES-256-GCM of the contents. The key is made from the owner's backup
 * password with PBKDF2, because the file is kept away from the phone, where the PIN's hardware key cannot
 * protect it. The PIN and the fingerprint are never in it: the new phone gets its own.
 */
object Backup {
    /** [databases]: each country's code and its (already encrypted) database file. [look]: how the app looks. */
    class Contents(val made: Long, val databaseVersion: Int, val key: ByteArray, val databases: Map<String, ByteArray>, val look: Map<String, String>)

    class NotABackup(message: String) : Exception(message)
    class WrongPassword : Exception("That password does not open this backup, or the file is damaged.")

    const val SHORTEST = 10
    const val LARGEST = 200 * 1024 * 1024
    private val MAGIC = "MTBACKUP1".toByteArray(Charsets.US_ASCII)
    private const val SALT = 16
    private const val IV = 12
    private const val ROUNDS = 600_000

    /** What is wrong with a new backup password, or null if it will do. */
    fun problem(password: String): String? = when {
        password.length < SHORTEST -> "Use at least $SHORTEST characters."
        password.all { it.isDigit() } -> "Use some letters as well, not only digits."
        password.toSet().size < 5 -> "Use more different characters."
        else -> null
    }

    fun seal(c: Contents, password: String): ByteArray {
        val plain = ByteArrayOutputStream()
        DataOutputStream(plain).apply {
            writeLong(c.made); writeInt(c.databaseVersion)
            writeInt(c.key.size); write(c.key)
            writeInt(c.databases.size)
            for ((code, bytes) in c.databases) { writeUTF(code); writeInt(bytes.size); write(bytes) }
            writeInt(c.look.size)
            for ((k, v) in c.look) { writeUTF(k); writeUTF(v) }
        }
        val salt = ByteArray(SALT).also(SecureRandom()::nextBytes)
        val iv = ByteArray(IV).also(SecureRandom()::nextBytes)
        return MAGIC + salt + iv + cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(plain.toByteArray())
    }

    fun open(file: ByteArray, password: String): Contents {
        val head = MAGIC.size + SALT + IV
        if (file.size <= head || !file.copyOf(MAGIC.size).contentEquals(MAGIC)) throw NotABackup("That file is not a Money tracker backup.")
        val salt = file.copyOfRange(MAGIC.size, MAGIC.size + SALT)
        val iv = file.copyOfRange(MAGIC.size + SALT, head)
        val plain = try { cipher(Cipher.DECRYPT_MODE, password, salt, iv).doFinal(file, head, file.size - head) }
            catch (e: AEADBadTagException) { throw WrongPassword() }
        DataInputStream(ByteArrayInputStream(plain)).apply {
            fun bytes() = ByteArray(readInt()).also(::readFully)
            val made = readLong(); val version = readInt(); val key = bytes()
            val databases = buildMap { repeat(readInt()) { put(readUTF(), bytes()) } }
            val look = buildMap { repeat(readInt()) { put(readUTF(), readUTF()) } }
            return Contents(made, version, key, databases, look)
        }
    }

    private fun cipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        // The same letters typed on another keyboard can be stored differently; this makes them the same.
        val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), salt, ROUNDS, 256)
        val key = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); updateAAD(MAGIC) }
    }
}
