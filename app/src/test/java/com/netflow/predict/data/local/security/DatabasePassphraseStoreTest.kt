package com.netflow.predict.data.local.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStoreException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class DatabasePassphraseStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    /** Software AES-GCM stand-in for the AndroidKeyStore wrapper. */
    private class FakeWrapper : SecretWrapper {
        var key: SecretKey? = null
        var deletes = 0
        var failUnwrapTimes = 0
        var unwrapCalls = 0

        override fun wrap(plaintext: ByteArray): WrappedSecret {
            val k = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, k)
            return WrappedSecret(cipher.iv, cipher.doFinal(plaintext))
        }

        override fun unwrap(secret: WrappedSecret): ByteArray {
            unwrapCalls++
            if (failUnwrapTimes > 0) {
                failUnwrapTimes--
                throw KeyStoreException("keystore busy")
            }
            val k = key ?: throw SecretUnrecoverableException("no key")
            return try {
                Cipher.getInstance("AES/GCM/NoPadding").run {
                    init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, secret.iv))
                    doFinal(secret.ciphertext)
                }
            } catch (e: AEADBadTagException) {
                throw SecretUnrecoverableException("tampered", e)
            }
        }

        override fun deleteKey() {
            deletes++
            key = null
        }
    }

    private val sleeps = mutableListOf<Long>()

    private fun store(file: File, wrapper: SecretWrapper) =
        DatabasePassphraseStore(keyFile = file, wrapper = wrapper, random = SecureRandom(), sleep = { sleeps += it })

    private fun keyFile() = File(folder.root, "netflow_db.key")

    @Test
    fun `first run creates a new key in SQLCipher raw-key format`() {
        val wrapper = FakeWrapper()
        val key = store(keyFile(), wrapper).obtain()
        assertTrue(key.isNew)
        assertEquals(67, key.sqlCipherKey.size)
        val text = String(key.sqlCipherKey, Charsets.US_ASCII)
        assertTrue(text.matches(Regex("x'[0-9a-f]{64}'")))
        assertTrue(keyFile().exists())
        assertFalse("raw key never stored in the clear", keyFile().readBytes().toString(Charsets.ISO_8859_1).contains(text.substring(2, 66)))
    }

    @Test
    fun `the same key is returned on later opens`() {
        val wrapper = FakeWrapper()
        val first = store(keyFile(), wrapper).obtain()
        val second = store(keyFile(), wrapper).obtain()
        assertFalse(second.isNew)
        assertArrayEquals(first.sqlCipherKey, second.sqlCipherKey)
    }

    @Test
    fun `a corrupted key file starts over with a new key`() {
        val wrapper = FakeWrapper()
        val first = store(keyFile(), wrapper).obtain()
        keyFile().writeBytes(byteArrayOf(9, 9, 9))
        val second = store(keyFile(), wrapper).obtain()
        assertTrue(second.isNew)
        assertFalse(first.sqlCipherKey.contentEquals(second.sqlCipherKey))
        assertEquals(1, wrapper.deletes)
    }

    @Test
    fun `a lost wrapping key starts over with a new key`() {
        val wrapper = FakeWrapper()
        store(keyFile(), wrapper).obtain()
        wrapper.key = null
        val again = store(keyFile(), wrapper).obtain()
        assertTrue(again.isNew)
        assertFalse(store(keyFile(), wrapper).obtain().isNew)
    }

    @Test
    fun `tampered ciphertext starts over with a new key`() {
        val wrapper = FakeWrapper()
        store(keyFile(), wrapper).obtain()
        val bytes = keyFile().readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x01).toByte()
        keyFile().writeBytes(bytes)
        assertTrue(store(keyFile(), wrapper).obtain().isNew)
    }

    @Test
    fun `transient keystore failures are retried without losing the key`() {
        val wrapper = FakeWrapper()
        val first = store(keyFile(), wrapper).obtain()
        wrapper.failUnwrapTimes = 2
        val second = store(keyFile(), wrapper).obtain()
        assertFalse(second.isNew)
        assertArrayEquals(first.sqlCipherKey, second.sqlCipherKey)
        assertEquals(listOf(100L, 300L), sleeps)
        assertEquals(0, wrapper.deletes)
    }

    @Test
    fun `persistent keystore failures throw instead of discarding data`() {
        val wrapper = FakeWrapper()
        store(keyFile(), wrapper).obtain()
        wrapper.failUnwrapTimes = 100
        try {
            store(keyFile(), wrapper).obtain()
            fail("expected an exception")
        } catch (e: IllegalStateException) {
            assertTrue(e.cause is KeyStoreException)
        }
        assertEquals(0, wrapper.deletes)
        assertTrue(keyFile().exists())
    }

    @Test
    fun `raw key encoding is lower-case hex wrapped in x quotes`() {
        val raw = ByteArray(32) { it.toByte() }
        val encoded = String(DatabasePassphraseStore.toSqlCipherKey(raw), Charsets.US_ASCII)
        assertEquals("x'000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f'", encoded)
    }
}
