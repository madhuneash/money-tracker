package app.moneytracker.security

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Holds the database key, never in the clear on disk.
 *
 * - PIN: key = Keystore( AES-GCM( PBKDF2(PIN), dbKey ) ). The outer layer is a hardware-backed key that
 *   never leaves this phone, so the PIN cannot be guessed on another computer from a copy of the files.
 * - Fingerprint/face: a second copy, wrapped by a Keystore key that works only after a strong
 *   biometric check and is cancelled if a new fingerprint is enrolled.
 * - Wrong PINs lock the app for longer and longer.
 */
/** The phone's key store failed (not a wrong PIN): shown to you, never counted as a try. */
class KeyStoreProblem(message: String, cause: Throwable?) : Exception(message, cause)

class Vault(context: Context) {
    private val filesDir = context.filesDir
    private val prefs: SharedPreferences = context.getSharedPreferences("vault", Context.MODE_PRIVATE)
    private val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    private val random = SecureRandom()

    val isSetUp: Boolean get() = prefs.contains(PIN_WRAPPED)
    val biometricEnabled: Boolean get() = prefs.contains(BIO_WRAPPED)

    sealed interface PinResult {
        class Unlocked(val key: ByteArray) : PinResult
        class Wrong(val triesBeforeLockout: Int) : PinResult
        class LockedOut(val untilMillis: Long) : PinResult
    }

    /** First run: makes the database key (or takes a backup's) and protects it with the PIN. Returns the key. */
    fun create(pin: CharArray, from: ByteArray? = null): ByteArray {
        require(pin.size in 6..12 && pin.all { it.isDigit() }) { "Use 6 to 12 digits." }
        val dbKey = from?.copyOf() ?: ByteArray(32).also(random::nextBytes)
        // A first try that failed part-way may have left keys behind; start clean.
        runCatching { keyStore.deleteEntry(DEVICE_KEY) }
        runCatching { keyStore.deleteEntry(BIO_KEY) }
        storePin(pin, dbKey)
        return dbKey
    }

    /** Which kind of hardware key this phone accepted, for Settings and for diagnosing problems. */
    val keyKind: String get() = prefs.getString(KEY_KIND, "") ?: ""

    /**
     * How many digits the PIN has (never the digits), so the lock screen can open the moment the last one is
     * typed. 0 until it is known: set with the PIN, or learnt at the first unlock with it after an update.
     */
    val pinLength: Int get() = prefs.getInt(PIN_LENGTH, 0)

    fun lockedOutUntil(): Long = prefs.getLong(LOCKED_UNTIL, 0).takeIf { it > System.currentTimeMillis() } ?: 0

    /**
     * [carriesOn]: the same try with one more digit typed, for a PIN whose length is not known yet. It is part
     * of the try already counted when its first six digits were checked, so it is not counted again.
     */
    fun unlock(pin: CharArray, carriesOn: Boolean = false): PinResult {
        if (!carriesOn) lockedOutUntil().takeIf { it > 0 }?.let { return PinResult.LockedOut(it) }
        val salt = decode(prefs.getString(SALT, null)!!)
        // A key store failure is not a wrong PIN, so it is reported apart and never counted as a try.
        val inner = try {
            deviceDecrypt(decode(prefs.getString(PIN_WRAPPED, null)!!))
        } catch (e: Exception) {
            throw KeyStoreProblem("This phone's secure key store could not open your data (${e.javaClass.simpleName}).", e)
        }
        return try {
            val key = gcmDecrypt(pinKey(pin, salt), inner)
            prefs.edit().putInt(FAILURES, 0).remove(LOCKED_UNTIL).putInt(PIN_LENGTH, pin.size).apply()
            PinResult.Unlocked(key)
        } catch (e: AEADBadTagException) {
            if (carriesOn) return PinResult.Wrong(FREE_TRIES - prefs.getInt(FAILURES, 0))
            val failures = prefs.getInt(FAILURES, 0) + 1
            val edit = prefs.edit().putInt(FAILURES, failures)
            // 5 wrong: 30 seconds; each further wrong PIN doubles it, up to an hour.
            if (failures >= FREE_TRIES) {
                val wait = minOf(30_000L shl (failures - FREE_TRIES), 3_600_000L)
                edit.putLong(LOCKED_UNTIL, System.currentTimeMillis() + wait)
            }
            edit.apply()
            if (failures >= FREE_TRIES) PinResult.LockedOut(prefs.getLong(LOCKED_UNTIL, 0))
            else PinResult.Wrong(FREE_TRIES - failures)
        }
    }

    fun changePin(dbKey: ByteArray, newPin: CharArray) {
        require(newPin.size in 6..12 && newPin.all { it.isDigit() }) { "Use 6 to 12 digits." }
        storePin(newPin, dbKey)
    }

    private fun storePin(pin: CharArray, dbKey: ByteArray) {
        val salt = ByteArray(16).also(random::nextBytes)
        val inner = gcmEncrypt(pinKey(pin, salt), dbKey)
        prefs.edit()
            .putString(SALT, encode(salt))
            .putString(PIN_WRAPPED, encode(deviceEncrypt(inner)))
            .putInt(FAILURES, 0).remove(LOCKED_UNTIL)
            .putInt(PIN_LENGTH, pin.size)
            .commit()
    }

    // ------------------------------------------------------------ biometrics

    /**
     * Two ways to tie the key to a fingerprint:
     * - bound (preferred): each use of the key is approved by one fingerprint check, made for that use;
     * - timed (fallback): the key works for [TIMED_SECONDS] seconds after a strong fingerprint check.
     *   Some phones' key stores (seen on budget MediaTek phones) reject the bound kind, during setup or
     *   after a successful touch. Both still need a strong fingerprint; the PIN copy is untouched.
     */
    val biometricTimed: Boolean get() = prefs.getBoolean(BIO_TIMED, false)

    /**
     * Makes a new fingerprint key. Bound: returns a cipher for the prompt, then pass the unlocked cipher
     * to [finishBiometricSetup]. Timed: returns null; show the prompt with no cipher, then call
     * [finishBiometricSetup] with null.
     */
    fun startBiometricSetup(timed: Boolean): Cipher? {
        runCatching { keyStore.deleteEntry(BIO_KEY) }
        val spec = KeyGenParameterSpec.Builder(BIO_KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                val seconds = if (timed) TIMED_SECONDS else 0
                if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(seconds, KeyProperties.AUTH_BIOMETRIC_STRONG)
                else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(if (timed) seconds else -1)
            }
        val key = generate(spec.build())
        return if (timed) null else Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
    }

    /** After a successful fingerprint check: [cipher] from the prompt (bound), or null (timed). */
    fun finishBiometricSetup(cipher: Cipher?, dbKey: ByteArray) {
        val c = cipher ?: Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, keyStore.getKey(BIO_KEY, null) as SecretKey) }
        val sealed = c.iv + c.doFinal(dbKey)
        prefs.edit().putString(BIO_WRAPPED, encode(sealed)).putBoolean(BIO_TIMED, cipher == null).commit()
    }

    /**
     * The cipher for the unlock prompt (bound), or null for a prompt with no cipher (timed).
     * Throws [FingerprintsChanged] if the copy can no longer be opened: the PIN still works.
     */
    fun biometricUnlockCipher(): Cipher? = try {
        val sealed = decode(prefs.getString(BIO_WRAPPED, null) ?: throw FingerprintsChanged())
        val key = keyStore.getKey(BIO_KEY, null) as SecretKey
        if (biometricTimed) null
        else Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV)) }
    } catch (e: Exception) {
        disableBiometric()
        throw FingerprintsChanged()
    }

    /** After a successful fingerprint check: [cipher] from the prompt (bound), or null (timed). */
    fun finishBiometricUnlock(cipher: Cipher?): ByteArray {
        val sealed = decode(prefs.getString(BIO_WRAPPED, null) ?: throw FingerprintsChanged())
        val c = cipher ?: Cipher.getInstance(GCM).apply {
            init(Cipher.DECRYPT_MODE, keyStore.getKey(BIO_KEY, null) as SecretKey, GCMParameterSpec(128, sealed, 0, IV))
        }
        val key = c.doFinal(sealed, IV, sealed.size - IV)
        prefs.edit().putInt(FAILURES, 0).remove(LOCKED_UNTIL).apply()
        return key
    }

    fun disableBiometric() {
        prefs.edit().remove(BIO_WRAPPED).remove(BIO_TIMED).commit()
        runCatching { keyStore.deleteEntry(BIO_KEY) }
    }

    class FingerprintsChanged : Exception("Fingerprints changed")

    /** Forgets every key. The encrypted database can then never be opened again. */
    fun destroy() {
        prefs.edit().clear().commit()
        runCatching { keyStore.deleteEntry(BIO_KEY) }
        runCatching { keyStore.deleteEntry(DEVICE_KEY) }
    }

    // ------------------------------------------------------------ small secrets

    /**
     * Keeps [text] (such as a cloud service's key) locked twice, like the PIN's copy: by the data's own key, so it opens
     * only while the app is unlocked, and by this phone's hardware. It is in no database, so no backup or sync holds it.
     */
    fun keepSecret(name: String, text: String?, dbKey: ByteArray) {
        if (text == null) { prefs.edit().remove(SECRET + name).commit(); return }
        prefs.edit().putString(SECRET + name, encode(deviceEncrypt(gcmEncrypt(secretKey(name, dbKey), text.toByteArray())))).commit()
    }

    /** Null when there is none, or it was sealed on another phone or for other data. */
    fun secret(name: String, dbKey: ByteArray): String? = prefs.getString(SECRET + name, null)?.let {
        runCatching { gcmDecrypt(secretKey(name, dbKey), deviceDecrypt(decode(it))).decodeToString() }.getOrNull()
    }

    private fun secretKey(name: String, dbKey: ByteArray): SecretKeySpec = javax.crypto.Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(dbKey, "HmacSHA256"))
        SecretKeySpec(doFinal("money tracker secret: $name".toByteArray()), "AES")
    }

    // ------------------------------------------------------------ helpers

    /**
     * The hardware key that wraps the PIN-protected copy. Phones differ in what their key store accepts
     * (some claim a separate security chip they cannot use, or refuse "only while unlocked"), so the
     * strongest choice that this phone both creates and actually uses is kept.
     */
    private fun deviceKey(): SecretKey {
        (keyStore.getKey(DEVICE_KEY, null) as? SecretKey)?.let { return it }
        val choices = listOf(
            Triple(true, true, "security chip, only while the phone is unlocked"),
            Triple(false, true, "secure hardware, only while the phone is unlocked"),
            Triple(false, false, "secure hardware"),
        )
        var last: Exception? = null
        // Test builds only: a file can make the first N kinds fail, to try the fallback on an emulator.
        val failFirst = if (app.moneytracker.BuildConfig.DEBUG) runCatching { java.io.File(filesDir, "test-fail-keys").readText().trim().toInt() }.getOrDefault(0) else 0
        for ((n, choice) in choices.withIndex()) {
            val (strongBox, whileUnlocked, kind) = choice
            try {
                if (n < failFirst) throw java.security.ProviderException("Simulated key store refusal (test build)")
                val key = generate(KeyGenParameterSpec.Builder(DEVICE_KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .setIsStrongBoxBacked(strongBox)
                    .apply { if (whileUnlocked) setUnlockedDeviceRequired(true) }
                    .build())
                selfTest(key)
                prefs.edit().putString(KEY_KIND, kind).apply()
                return key
            } catch (e: Exception) {
                last = e
                runCatching { keyStore.deleteEntry(DEVICE_KEY) }
            }
        }
        throw KeyStoreProblem("This phone's secure key store refused every kind of key (${last?.javaClass?.simpleName}: ${last?.message}).", last)
    }

    /** A key some phones create but then cannot use; finding out now beats losing data later. */
    private fun selfTest(key: SecretKey) {
        val probe = byteArrayOf(1, 2, 3, 4)
        val c = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key) }
        val sealed = c.iv + c.doFinal(probe)
        val d = Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV)) }
        check(d.doFinal(sealed, IV, sealed.size - IV).contentEquals(probe)) { "Key self-test failed" }
    }

    private fun generate(spec: KeyGenParameterSpec): SecretKey =
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()

    private fun deviceEncrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, deviceKey()) }
        return c.iv + c.doFinal(plain)
    }

    private fun deviceDecrypt(sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, deviceKey(), GCMParameterSpec(128, sealed, 0, IV)) }
        return c.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun pinKey(pin: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(pin, salt, PBKDF2_ROUNDS, 256)
        try {
            val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return SecretKeySpec(bytes, "AES").also { bytes.fill(0) }
        } finally {
            spec.clearPassword()
        }
    }

    private fun gcmEncrypt(key: SecretKey, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV).also(random::nextBytes)
        val c = Cipher.getInstance(GCM).apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(plain)
    }

    private fun gcmDecrypt(key: SecretKey, sealed: ByteArray): ByteArray {
        val c = Cipher.getInstance(GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV)) }
        return c.doFinal(sealed, IV, sealed.size - IV)
    }

    private fun encode(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val GCM = "AES/GCM/NoPadding"
        const val IV = 12
        const val DEVICE_KEY = "money_tracker_device"
        const val BIO_KEY = "money_tracker_biometric"
        const val PBKDF2_ROUNDS = 210_000
        const val FREE_TRIES = 5
        const val SALT = "salt"
        const val PIN_WRAPPED = "pin_wrapped"
        const val BIO_WRAPPED = "bio_wrapped"
        const val BIO_TIMED = "bio_timed"
        const val TIMED_SECONDS = 10
        const val FAILURES = "failures"
        const val LOCKED_UNTIL = "locked_until"
        const val KEY_KIND = "key_kind"
        const val PIN_LENGTH = "pin_length"
        const val SECRET = "secret_"
    }
}
