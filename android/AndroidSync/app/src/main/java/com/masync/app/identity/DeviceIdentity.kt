package com.masync.app.identity

import android.content.Context
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * Per-device Ed25519 identity. v1 stores raw key bytes in EncryptedSharedPreferences
 * (no AndroidKeyStore backend — Keystore Ed25519 availability is patchy across OEMs).
 */
class DeviceIdentity(context: Context) {

    val deviceId: String
    val deviceName: String
    private val privKey: java.security.PrivateKey
    val publicKey: java.security.PublicKey
    val publicKeyB64: String
    private val sigFactory: KeyFactory

    init {
        val prefs = EncryptedSharedPreferences.create(
            context, "masync", MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        sigFactory = KeyFactory.getInstance("Ed25519")
        val gen = KeyPairGenerator.getInstance("Ed25519")
        var privB64 = prefs.getString("ed25519_priv", null)
        var pubRawB64 = prefs.getString("ed25519_pub_raw", null)
        var id = prefs.getString("device_id", null)
        var name = prefs.getString("device_name", null)

        if (privB64 == null || pubRawB64 == null) {
            val kp: KeyPair = gen.generateKeyPair()
            privB64 = Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP)
            pubRawB64 = Base64.encodeToString(RawKeyEncoding.extractRaw(kp.public.encoded), Base64.NO_WRAP)
            id = generateDeviceId()
            name = android.os.Build.MODEL.replace(" ", "-")
            prefs.edit().putString("ed25519_priv", privB64).putString("ed25519_pub_raw", pubRawB64)
                .putString("device_id", id).putString("device_name", name).apply()
        }

        deviceId = id!!
        deviceName = name!!
        publicKeyB64 = pubRawB64!!  // raw 32-byte Ed25519 public key, base64 — matches Mac's CryptoKit .rawRepresentation
        privKey = sigFactory.generatePrivate(PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)))
        val pubX509 = RawKeyEncoding.ed25519ToX509(Base64.decode(pubRawB64, Base64.NO_WRAP))
        publicKey = sigFactory.generatePublic(X509EncodedKeySpec(pubX509))
    }

    fun sign(data: ByteArray): ByteArray {
        val s = java.security.Signature.getInstance("Ed25519")
        s.initSign(privKey)
        s.update(data)
        return s.sign()
    }

    fun verify(sig: ByteArray, data: ByteArray, peerPubRawB64: String): Boolean {
        val rawBytes = Base64.decode(peerPubRawB64, Base64.NO_WRAP)
        val x509Bytes = RawKeyEncoding.ed25519ToX509(rawBytes)
        val peerPub = sigFactory.generatePublic(X509EncodedKeySpec(x509Bytes))
        val s = java.security.Signature.getInstance("Ed25519")
        s.initVerify(peerPub)
        s.update(data)
        return s.verify(sig)
    }

    private fun generateDeviceId(): String {
        val ts = System.currentTimeMillis().toString(16)
        val rand = (1..Long.MAX_VALUE).random().toString(16)
        return ts + rand
    }
}