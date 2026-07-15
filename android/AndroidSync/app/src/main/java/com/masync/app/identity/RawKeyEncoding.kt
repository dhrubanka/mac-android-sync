package com.masync.app.identity

/**
 * Converts between raw 32-byte key representations (used by CryptoKit on Mac)
 * and X.509 DER-encoded representations (used by JCA on Android).
 *
 * X.509 SubjectPublicKeyInfo for both Ed25519 and X25519 is a fixed 12-byte prefix
 * followed by the raw 32-byte key = 44 bytes total.
 */
object RawKeyEncoding {
    // Ed25519 OID 1.3.101.112 → 0x70
    private val ED25519_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    )
    // X25519 OID 1.3.101.110 → 0x6e
    private val X25519_PREFIX = byteArrayOf(
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x6e, 0x03, 0x21, 0x00
    )

    fun extractRaw(x509: ByteArray): ByteArray {
        require(x509.size >= 32) { "X.509 key too short: ${x509.size}" }
        return x509.copyOfRange(x509.size - 32, x509.size)
    }

    fun ed25519ToX509(raw: ByteArray): ByteArray = ED25519_PREFIX + raw
    fun x25519ToX509(raw: ByteArray): ByteArray = X25519_PREFIX + raw
}