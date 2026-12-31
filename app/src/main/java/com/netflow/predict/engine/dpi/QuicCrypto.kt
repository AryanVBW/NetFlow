package com.netflow.predict.engine.dpi

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// ═════════════════════════════════════════════════════════════════════════════
//  QUIC Initial packet protection keys (RFC 9001 §5.2, RFC 9369 §3.3, and
//  draft-ietf-quic-tls-29 §5.2). Initial keys are derived from public values
//  (a per-version salt and the client's Destination Connection ID), which is
//  what lets an on-path observer read the ClientHello.
// ═════════════════════════════════════════════════════════════════════════════

/** QUIC versions whose client Initial packets can be decrypted. */
internal enum class QuicVersion(
    val wireValue: Long,
    val label: String,
    private val saltHex: String,
    val keyLabel: String,
    val ivLabel: String,
    val hpLabel: String,
    /** Long-header packet type bits ((first byte >> 4) & 3) for Initial, Retry. */
    val initialType: Int,
    val retryType: Int,
) {
    V1(
        wireValue = 0x00000001L,
        label = "v1",
        saltHex = "38762cf7f55934b34d179ae6a4c80cadccbb7f0a",
        keyLabel = "quic key",
        ivLabel = "quic iv",
        hpLabel = "quic hp",
        initialType = 0,
        retryType = 3,
    ),
    V2(
        wireValue = 0x6b3343cfL,
        label = "v2",
        saltHex = "0dede3def700a6db819381be6e269dcbf9bd2ed9",
        keyLabel = "quicv2 key",
        ivLabel = "quicv2 iv",
        hpLabel = "quicv2 hp",
        initialType = 1,
        retryType = 0,
    ),
    DRAFT_29(
        wireValue = 0xff00001dL,
        label = "draft-29",
        saltHex = "afbfec289993d24c9e9786f19c6111e04390a899",
        keyLabel = "quic key",
        ivLabel = "quic iv",
        hpLabel = "quic hp",
        initialType = 0,
        retryType = 3,
    );

    val salt: ByteArray by lazy(LazyThreadSafetyMode.PUBLICATION) { hexToBytes(saltHex) }

    companion object {
        fun fromWire(value: Long): QuicVersion? = when (value) {
            V1.wireValue -> V1
            V2.wireValue -> V2
            DRAFT_29.wireValue -> DRAFT_29
            else -> null
        }

        /** Versions of the form 0x?a?a?a?a are reserved to exercise version negotiation (RFC 9000 §15). */
        fun isReserved(value: Long): Boolean = (value and 0x0f0f0f0fL) == 0x0a0a0a0aL
    }
}

/** Client Initial packet protection material: AEAD key, IV and header-protection key. */
internal class QuicInitialKeys(val key: ByteArray, val iv: ByteArray, val hp: ByteArray) {
    val aeadKey = SecretKeySpec(key, "AES")
    val headerKey = SecretKeySpec(hp, "AES")
}

/** HKDF-SHA256 (RFC 5869) with the TLS 1.3 HKDF-Expand-Label construction (RFC 8446 §7.1). */
internal object QuicKeyDerivation {

    private const val AES_128_KEY_LENGTH = 16
    private const val AEAD_IV_LENGTH = 12
    private const val SECRET_LENGTH = 32
    private const val HMAC = "HmacSHA256"

    /** Derives the client Initial keys for [version] from the Destination Connection ID. */
    fun clientInitialKeys(
        mac: Mac,
        version: QuicVersion,
        dcid: ByteArray,
        dcidOffset: Int,
        dcidLength: Int,
    ): QuicInitialKeys {
        val initialSecret =
            extract(mac = mac, salt = version.salt, ikm = dcid, offset = dcidOffset, length = dcidLength)
        val clientSecret = expandLabel(mac = mac, secret = initialSecret, label = "client in", length = SECRET_LENGTH)
        return QuicInitialKeys(
            key = expandLabel(mac = mac, secret = clientSecret, label = version.keyLabel, length = AES_128_KEY_LENGTH),
            iv = expandLabel(mac = mac, secret = clientSecret, label = version.ivLabel, length = AEAD_IV_LENGTH),
            hp = expandLabel(mac = mac, secret = clientSecret, label = version.hpLabel, length = AES_128_KEY_LENGTH),
        )
    }

    /** HKDF-Extract(salt, ikm) = HMAC-SHA256(salt, ikm[offset until offset + length]). */
    fun extract(mac: Mac, salt: ByteArray, ikm: ByteArray, offset: Int, length: Int): ByteArray {
        mac.init(SecretKeySpec(salt, HMAC))
        mac.update(ikm, offset, length)
        return mac.doFinal()
    }

    /** HKDF-Expand-Label(secret, label, "", length) for length ≤ 32 (a single HMAC block). */
    fun expandLabel(mac: Mac, secret: ByteArray, label: String, length: Int): ByteArray {
        val fullLabel = "tls13 $label".toByteArray(Charsets.US_ASCII)
        val info = ByteArray(2 + 1 + fullLabel.size + 1 + 1)
        info[0] = (length ushr 8).toByte()
        info[1] = length.toByte()
        info[2] = fullLabel.size.toByte()
        System.arraycopy(fullLabel, 0, info, 3, fullLabel.size)
        info[3 + fullLabel.size] = 0 // empty context
        info[4 + fullLabel.size] = 1 // HKDF-Expand block counter T(1)
        mac.init(SecretKeySpec(secret, HMAC))
        return mac.doFinal(info).copyOf(length)
    }

    /** A fresh HMAC-SHA256 instance; callers keep and reuse it. */
    fun newMac(): Mac = Mac.getInstance(HMAC)
}
