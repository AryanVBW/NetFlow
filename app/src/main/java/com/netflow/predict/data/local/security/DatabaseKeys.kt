package com.netflow.predict.data.local.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// ═════════════════════════════════════════════════════════════════════════════
//  Database key management.
//
//  The SQLCipher key is 32 random bytes generated once per installation. It is stored
//  only in wrapped form (AES-256-GCM with a non-exportable AndroidKeyStore key) in
//  noBackupFilesDir, so the database file is useless without this device's keystore.
// ═════════════════════════════════════════════════════════════════════════════

// ── Wrapping abstraction ─────────────────────────────────────────────────────

/** Ciphertext of a wrapped secret plus the nonce used to produce it. */
class WrappedSecret(val iv: ByteArray, val ciphertext: ByteArray)

/** The wrapped secret can never be recovered (key invalidated or deleted, or data tampered with). */
class SecretUnrecoverableException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Encrypts small secrets with a key that never leaves secure hardware. */
interface SecretWrapper {
    /** Encrypts [plaintext], creating the wrapping key first if it does not exist. */
    fun wrap(plaintext: ByteArray): WrappedSecret

    /**
     * Decrypts [secret].
     * @throws SecretUnrecoverableException when the secret can never be decrypted again.
     * @throws Exception (anything else) for failures that may be transient.
     */
    fun unwrap(secret: WrappedSecret): ByteArray

    /** Deletes the wrapping key (used when starting over with a fresh secret). */
    fun deleteKey()
}

/** [SecretWrapper] backed by an AES-256-GCM key in AndroidKeyStore (non-exportable, no user authentication). */
class KeystoreSecretWrapper(private val alias: String = DEFAULT_ALIAS) : SecretWrapper {

    override fun wrap(plaintext: ByteArray): WrappedSecret {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: generateKey())
        return WrappedSecret(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
    }

    override fun unwrap(secret: WrappedSecret): ByteArray {
        val key = try {
            existingKey()
        } catch (e: UnrecoverableKeyException) {
            throw SecretUnrecoverableException("Wrapping key cannot be loaded", e)
        } ?: throw SecretUnrecoverableException("Wrapping key does not exist")
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, secret.iv))
            cipher.doFinal(secret.ciphertext)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw SecretUnrecoverableException("Wrapping key was invalidated", e)
        } catch (e: AEADBadTagException) {
            throw SecretUnrecoverableException("Wrapped secret failed authentication", e)
        }
    }

    override fun deleteKey() {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun generateKey(): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            .apply { init(spec) }
            .generateKey()
    }

    companion object {
        const val DEFAULT_ALIAS = "netflow_database_key_wrapper"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
    }
}

// ── Passphrase store ─────────────────────────────────────────────────────────

/**
 * Database key material.
 * @property sqlCipherKey SQLCipher raw-key passphrase (`x'<64 hex digits>'`): the random key is used
 *   directly, skipping the passphrase KDF that a high-entropy key does not need.
 * @property isNew true when a new key was generated: any existing database file cannot be opened
 *   with it and must be deleted before opening.
 */
class DatabaseKey(val sqlCipherKey: ByteArray, val isNew: Boolean)

/**
 * Generates, persists and recovers the database key. Pure JVM (the keystore sits behind
 * [SecretWrapper]), so the recovery rules are unit-tested.
 *
 * Recovery rules: a missing key file means first run (new key). A malformed file or a
 * [SecretUnrecoverableException] means the old key is gone for good, so a new key is created
 * and the caller discards the database. Other failures are retried with back-off and then
 * rethrown, so a briefly unavailable keystore (e.g. right after boot) never destroys data.
 */
class DatabasePassphraseStore(
    private val keyFile: File,
    private val wrapper: SecretWrapper,
    private val random: SecureRandom = SecureRandom(),
    private val retryDelaysMs: List<Long> = listOf(100L, 300L, 1_000L, 3_000L),
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {

    @Synchronized
    fun obtain(): DatabaseKey = withRetry {
        if (!keyFile.exists()) return@withRetry createKey()
        val wrapped = readWrapped() ?: return@withRetry createKey(discardWrappingKey = true)
        val raw = try {
            wrapper.unwrap(wrapped)
        } catch (_: SecretUnrecoverableException) {
            return@withRetry createKey(discardWrappingKey = true)
        }
        try {
            if (raw.size != RAW_KEY_BYTES) createKey(discardWrappingKey = true)
            else DatabaseKey(sqlCipherKey = toSqlCipherKey(raw), isNew = false)
        } finally {
            raw.fill(0)
        }
    }

    /** Runs [block], retrying failures that may be transient (anything but an unrecoverable secret). */
    private inline fun <T> withRetry(block: () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: Exception) {
                if (attempt >= retryDelaysMs.size) throw IllegalStateException("Database key unavailable", e)
                sleep(retryDelaysMs[attempt])
                attempt++
            }
        }
    }

    private fun createKey(discardWrappingKey: Boolean = false): DatabaseKey {
        if (discardWrappingKey) {
            try {
                wrapper.deleteKey()
            } catch (_: GeneralSecurityException) {
                // A key that cannot be deleted is replaced by wrap() below when it cannot be loaded.
            }
        }
        val raw = ByteArray(RAW_KEY_BYTES).also(random::nextBytes)
        try {
            writeWrapped(wrapper.wrap(raw))
            return DatabaseKey(sqlCipherKey = toSqlCipherKey(raw), isNew = true)
        } finally {
            raw.fill(0)
        }
    }

    /** File format: version (1 byte), IV length (1 byte), IV, ciphertext with GCM tag. Null when malformed. */
    private fun readWrapped(): WrappedSecret? {
        val bytes = try {
            keyFile.readBytes()
        } catch (_: IOException) {
            return null
        }
        if (bytes.size < 2 || bytes[0] != FORMAT_VERSION) return null
        val ivLength = bytes[1].toInt() and 0xFF
        if (ivLength !in MIN_IV_BYTES..MAX_IV_BYTES || bytes.size <= 2 + ivLength) return null
        return WrappedSecret(
            iv = bytes.copyOfRange(2, 2 + ivLength),
            ciphertext = bytes.copyOfRange(2 + ivLength, bytes.size),
        )
    }

    /** Writes atomically (temp file, fsync, rename) so a crash never leaves a truncated key file. */
    private fun writeWrapped(secret: WrappedSecret) {
        keyFile.parentFile?.mkdirs()
        val temp = File(keyFile.parentFile, keyFile.name + ".tmp")
        FileOutputStream(temp).use { out ->
            out.write(byteArrayOf(FORMAT_VERSION, secret.iv.size.toByte()))
            out.write(secret.iv)
            out.write(secret.ciphertext)
            out.fd.sync()
        }
        if (!temp.renameTo(keyFile)) {
            temp.delete()
            throw IOException("Could not persist the database key")
        }
    }

    companion object {
        const val RAW_KEY_BYTES = 32
        private const val FORMAT_VERSION: Byte = 1
        private const val MIN_IV_BYTES = 12
        private const val MAX_IV_BYTES = 16
        private val HEX = "0123456789abcdef".toCharArray()

        /** SQLCipher raw key syntax: `x'` + 64 hex digits + `'` (ASCII). */
        fun toSqlCipherKey(raw: ByteArray): ByteArray {
            val out = ByteArray(raw.size * 2 + 3)
            out[0] = 'x'.code.toByte()
            out[1] = '\''.code.toByte()
            raw.forEachIndexed { i, b ->
                val v = b.toInt() and 0xFF
                out[2 + i * 2] = HEX[v ushr 4].code.toByte()
                out[3 + i * 2] = HEX[v and 0x0F].code.toByte()
            }
            out[out.size - 1] = '\''.code.toByte()
            return out
        }
    }
}
