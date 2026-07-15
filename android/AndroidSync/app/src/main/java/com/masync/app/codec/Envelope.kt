package com.masync.app.codec

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * v1 wire format: length-prefixed JSON envelopes. See docs/PROTOCOL.md.
 * (Payload uses nullable fields so a single flat struct covers every message type.)
 */
@Serializable
data class Envelope(
    val v: Int = 1,
    val type: String,
    val deviceId: String,
    val seq: ULong = 0u,
    val inReplyTo: ULong? = null,
    val payload: Payload = Payload(),
) {
    companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        fun make(type: String, deviceId: String, seq: ULong = 0u, payload: Payload = Payload()) =
            Envelope(v = 1, type = type, deviceId = deviceId, seq = seq, payload = payload)
        const val PING = "Ping"; const val PONG = "Pong"
        const val PAIRING_HELLO = "PairingHello"; const val PAIRING_CHALLENGE = "PairingChallenge"
        const val PAIRING_CONFIRM = "PairingConfirm"; const val PAIRING_DONE = "PairingDone"; const val UNPAIR = "Unpair"
        const val CLIPBOARD_SYNC = "ClipboardSync"
        const val FILE_OFFER = "FileOffer"; const val FILE_ACCEPT = "FileAccept"; const val FILE_CHUNK = "FileChunk"
        const val FILE_ACK = "FileAck"; const val FILE_DONE = "FileDone"
        const val URL_OPEN = "UrlOpen"; const val BUFFER_APPEND = "BufferAppend"
        const val NOTIF_MIRROR = "NotificationMirror"; const val NOTIF_ACTION = "NotificationAction"
        const val SMS_LIST = "SmsList"; const val SMS_LIST_RESULT = "SmsListResult"; const val SMS_REPLY = "SmsReply"
        const val CALL_EVENT = "CallEvent"; const val CALL_ACTION = "CallAction"
        const val CONTACT_LIST = "ContactList"; const val CONTACT_LIST_RESULT = "ContactListResult"; const val ERROR = "Error"
    }
}

@Serializable
data class FileRef(
    val name: String, val mime: String, val sizeBytes: Long, val uri: String? = null
)

@Serializable
data class BufferEntry(
    val id: String, val kind: String,
    val text: String? = null, val imageB64: String? = null, val fileRef: FileRef? = null,
    val originDeviceId: String? = null, val ts: String? = null,
)

@Serializable
data class SmsThread(val id: String, val peer: String, val lastBody: String, val ts: String)

@Serializable
data class ContactEntry(val id: String, val name: String, val number: String)

@Serializable
data class Payload(
    var deviceId: String? = null,
    var pubKeyB64: String? = null,
    var nonce: String? = null,
    var pinTagB64: String? = null,
    var sigB64: String? = null,
    var certPem: String? = null,
    var features: List<String>? = null,
    var ok: Boolean? = null,
    var reason: String? = null,
    var kind: String? = null,
    var text: String? = null,
    var imageB64: String? = null,
    var fileRef: FileRef? = null,
    var originDeviceId: String? = null,
    var changeCount: ULong? = null,
    var ts: String? = null,
    var fileId: String? = null,
    var name: String? = null,
    var mime: String? = null,
    var sizeBytes: Long? = null,
    var chunkSize: Int? = null,
    var totalChunks: Int? = null,
    var chunkIndex: Int? = null,
    var offset: Long? = null,
    var dataB64: String? = null,
    var sha256B64: String? = null,
    var accept: Boolean? = null,
    var url: String? = null,
    var entry: BufferEntry? = null,
    var notifId: String? = null,
    var app: String? = null,
    var title: String? = null,
    var actions: List<String>? = null,
    var replySupported: Boolean? = null,
    var action: String? = null,
    var replyText: String? = null,
    var threads: List<SmsThread>? = null,
    var threadId: String? = null,
    var body: String? = null,
    var callId: String? = null,
    var number: String? = null,
    var contactName: String? = null,
    var muted: Boolean? = null,
    var contacts: List<ContactEntry>? = null,
    var query: String? = null,
    var audioPort: Int? = null,
    var code: String? = null,
    var msg: String? = null,
    var refSeq: ULong? = null,
)