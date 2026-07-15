package com.masync.app.security

import com.masync.app.codec.Envelope
import com.masync.app.codec.Frame
import com.masync.app.identity.DeviceIdentity
import com.masync.app.identity.RawKeyEncoding
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * CryptoKit-equivalent secure channel over a TCP socket:
 *  - ephemeral X25519 key agreement HKDF → AES-GCM key
 *  - Ed25519-signed handshake hello so the peer pins our long-term identity
 * Crypto: javax.crypto AES-GCM + JCA X25519/Ed25519 (Android API 33+/Java 17).
 */
class SecureChannel(
    private val identity: DeviceIdentity,
    private val inp: DataInputStream,
    private val out: DataOutputStream,
) {
    @OptIn(ExperimentalEncodingApi::class)
    @Serializable private data class HandshakeHello(
        val deviceId: String, val ed25519PubB64: String,
        val ecdhPubB64: String, val sigB64: String, val features: List<String>? = null
    )

    var peerDeviceId: String = ""
    var peerEd25519PubB64: String = ""
    var onEnvelope: (Envelope.() -> Unit)? = null

    @OptIn(ExperimentalEncodingApi::class)
    @Throws(IOException::class)
    fun handshake() {
        val kf = KeyFactory.getInstance("X25519")
        val ephem: KeyPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
        // Extract raw 32-byte X25519 public key (matches Mac's CryptoKit .rawRepresentation)
        val ecdhPubRaw = RawKeyEncoding.extractRaw(ephem.public.encoded)
        val sig = identity.sign((identity.deviceId.toByteArray() + ecdhPubRaw))
        val hello = HandshakeHello(
            identity.deviceId, identity.publicKeyB64,
            Base64.encode(ecdhPubRaw), Base64.encode(sig),
            features = listOf("notif", "sms", "call", "buffer")
        )
        val body = Envelope.json.encodeToString(hello).toByteArray()
        Frame.write(out, body)
        android.util.Log.i("masync", "handshake hello sent: deviceId=${identity.deviceId.take(12)}")

        val peerBody = Frame.read(inp) ?: throw IOException("peer hello missing")
        android.util.Log.i("masync", "handshake hello received: ${peerBody.size} bytes")
        val peer = Envelope.json.decodeFromString<HandshakeHello>(String(peerBody))

        // Peer (Mac) sends raw 32-byte X25519 public key — reconstruct X.509 for JCA
        val peerEcdhRaw = Base64.decode(peer.ecdhPubB64)
        require(peerEcdhRaw.size == 32) { "peer ecdh pub key wrong size: ${peerEcdhRaw.size}" }
        val signed = peer.deviceId.toByteArray() + peerEcdhRaw
        require(identity.verify(Base64.decode(peer.sigB64), signed, peer.ed25519PubB64)) { "bad ed25519 sig on hello" }
        android.util.Log.i("masync", "handshake signature verified OK")

        val ka = KeyAgreement.getInstance("X25519")
        ka.init(ephem.private)
        val peerEcdhPub: PublicKey = kf.generatePublic(X509EncodedKeySpec(RawKeyEncoding.x25519ToX509(peerEcdhRaw)))
        ka.doPhase(peerEcdhPub, true)
        val rawShared = ka.generateSecret()
        android.util.Log.i("masync", "handshake ECDH complete, shared secret ${rawShared.size} bytes")
        // Salt must be deterministic across both sides. Sort lexicographically so
        // both sides derive the same salt regardless of who initiated.
        val saltParts = listOf(identity.deviceId, peer.deviceId).sorted()
        val salt = (saltParts[0] + saltParts[1]).toByteArray()
        val info = "masync-v1".toByteArray()
        val key = hkdf(rawShared, salt, info, 32)
        sessionKey = SecretKeySpec(key, "AES")
        peerDeviceId = peer.deviceId
        peerEd25519PubB64 = peer.ed25519PubB64
        android.util.Log.i("masync", "handshake DONE, peer=${peerDeviceId.take(12)}")
    }

    private var sessionKey: SecretKeySpec? = null

    @Throws(IOException::class)
    fun send(env: Envelope) {
        val key = sessionKey ?: throw IOException("channel not handshaken")
        val plain = Envelope.json.encodeToString(env).toByteArray()
        val nonce = ByteArray(12).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val ct = cipher.doFinal(plain)
        val combined = nonce + ct
        Frame.write(out, combined)
    }

    @Throws(IOException::class)
    fun readOne(): Envelope? {
        val key = sessionKey ?: throw IOException("channel not handshaken")
        val combined = Frame.read(inp) ?: return null
        require(combined.size >= 28) { "short frame" }
        val nonce = combined.copyOfRange(0, 12)
        val ct = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        val plain = cipher.doFinal(ct)
        return Envelope.json.decodeFromString(String(plain))
    }

    /** HKDF-SHA256 (RFC 5869) — small inline implementation. */
    private fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, len: Int): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(if (salt.isEmpty()) ByteArray(32) else salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(len)
        var t = ByteArray(0); var counter = 1; var pos = 0
        while (pos < len) {
            val input = t + info + byteArrayOf(counter.toByte())
            t = mac.doFinal(input)
            val take = minOf(t.size, len - pos)
            System.arraycopy(t, 0, out, pos, take)
            pos += take; counter++
        }
        return out
    }
}