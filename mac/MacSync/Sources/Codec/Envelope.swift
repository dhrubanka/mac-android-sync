import Foundation

/// Wire envelope. See docs/PROTOCOL.md. v1 wire format is length-prefixed JSON.
struct Envelope: Codable {
    var v: Int
    var type: MessageType
    var deviceId: String
    var seq: UInt64
    var inReplyTo: UInt64? = nil
    var payload: Payload

    enum MessageType: String, Codable, CaseIterable {
        case ping = "Ping", pong = "Pong"
        case pairingHello = "PairingHello", pairingChallenge = "PairingChallenge"
        case pairingConfirm = "PairingConfirm", pairingDone = "PairingDone"
        case unpair = "Unpair"
        case clipboardSync = "ClipboardSync"
        case fileOffer = "FileOffer", fileAccept = "FileAccept", fileChunk = "FileChunk"
        case fileAck = "FileAck", fileDone = "FileDone"
        case urlOpen = "UrlOpen"
        case bufferAppend = "BufferAppend"
        case notificationMirror = "NotificationMirror", notificationAction = "NotificationAction"
        case smsList = "SmsList", smsListResult = "SmsListResult", smsReply = "SmsReply"
        case callEvent = "CallEvent", callAction = "CallAction"
        case contactList = "ContactList", contactListResult = "ContactListResult"
        case error = "Error"
    }

    /// Flat payload: only the fields relevant to `type` are populated.
    struct Payload: Codable {
        // pairing
        var deviceId: String?
        var pubKeyB64: String?
        var nonce: String?
        var pinTagB64: String?
        var sigB64: String?
        var certPem: String?
        var features: [String]?
        var ok: Bool?
        var reason: String?
        // clipboard
        var kind: String?
        var text: String?
        var imageB64: String?
        var fileRef: FileRef?
        var originDeviceId: String?
        var changeCount: UInt64?
        var ts: String?
        // files
        var fileId: String?
        var name: String?
        var mime: String?
        var sizeBytes: Int64?
        var chunkSize: Int?
        var totalChunks: Int?
        var chunkIndex: Int?
        var offset: Int64?
        var dataB64: String?
        var sha256B64: String?
        var accept: Bool?
        // url
        var url: String?
        // buffer
        var entry: BufferEntry?
        // notifications
        var notifId: String?
        var app: String?
        var title: String?
        var actions: [String]?
        var replySupported: Bool?
        var action: String?
        var replyText: String?
        // sms / call / contacts
        var threads: [SmsThread]?
        var threadId: String?
        var body: String?
        var callId: String?
        var number: String?
        var contactName: String?
        var muted: Bool?
        // contacts
        var contacts: [ContactEntry]?
        var query: String?
        // audio handoff
        var audioPort: Int?
        // error
        var code: String?
        var msg: String?
        var refSeq: UInt64?

        enum CodingKeys: String, CodingKey {
            case deviceId, pubKeyB64, nonce, pinTagB64, sigB64, certPem, features, ok, reason
            case kind, text, imageB64, fileRef, originDeviceId, changeCount, ts
            case fileId, name, mime, sizeBytes, chunkSize, totalChunks, chunkIndex, offset, dataB64, sha256B64, accept
            case url
            case entry
            case notifId, app, title, actions, replySupported, action, replyText
            case threads, threadId, body, callId, number, contactName, muted, contacts, query
            case audioPort
            case code, msg, refSeq
        }

        // Mirror notifications reuse the `text` field on the wire; no separate field is needed.
        init() {}
        init(from d: Decoder) throws {
            let c = try d.container(keyedBy: CodingKeys.self)
            deviceId = try c.decodeIfPresent(String.self, forKey: .deviceId)
            pubKeyB64 = try c.decodeIfPresent(String.self, forKey: .pubKeyB64)
            nonce = try c.decodeIfPresent(String.self, forKey: .nonce)
            pinTagB64 = try c.decodeIfPresent(String.self, forKey: .pinTagB64)
            sigB64 = try c.decodeIfPresent(String.self, forKey: .sigB64)
            certPem = try c.decodeIfPresent(String.self, forKey: .certPem)
            features = try c.decodeIfPresent([String].self, forKey: .features)
            ok = try c.decodeIfPresent(Bool.self, forKey: .ok)
            reason = try c.decodeIfPresent(String.self, forKey: .reason)
            kind = try c.decodeIfPresent(String.self, forKey: .kind)
            text = try c.decodeIfPresent(String.self, forKey: .text)
            imageB64 = try c.decodeIfPresent(String.self, forKey: .imageB64)
            fileRef = try c.decodeIfPresent(FileRef.self, forKey: .fileRef)
            originDeviceId = try c.decodeIfPresent(String.self, forKey: .originDeviceId)
            changeCount = try c.decodeIfPresent(UInt64.self, forKey: .changeCount)
            ts = try c.decodeIfPresent(String.self, forKey: .ts)
            fileId = try c.decodeIfPresent(String.self, forKey: .fileId)
            name = try c.decodeIfPresent(String.self, forKey: .name)
            mime = try c.decodeIfPresent(String.self, forKey: .mime)
            sizeBytes = try c.decodeIfPresent(Int64.self, forKey: .sizeBytes)
            chunkSize = try c.decodeIfPresent(Int.self, forKey: .chunkSize)
            totalChunks = try c.decodeIfPresent(Int.self, forKey: .totalChunks)
            chunkIndex = try c.decodeIfPresent(Int.self, forKey: .chunkIndex)
            offset = try c.decodeIfPresent(Int64.self, forKey: .offset)
            dataB64 = try c.decodeIfPresent(String.self, forKey: .dataB64)
            sha256B64 = try c.decodeIfPresent(String.self, forKey: .sha256B64)
            accept = try c.decodeIfPresent(Bool.self, forKey: .accept)
            url = try c.decodeIfPresent(String.self, forKey: .url)
            entry = try c.decodeIfPresent(BufferEntry.self, forKey: .entry)
            notifId = try c.decodeIfPresent(String.self, forKey: .notifId)
            app = try c.decodeIfPresent(String.self, forKey: .app)
            title = try c.decodeIfPresent(String.self, forKey: .title)
            actions = try c.decodeIfPresent([String].self, forKey: .actions)
            replySupported = try c.decodeIfPresent(Bool.self, forKey: .replySupported)
            action = try c.decodeIfPresent(String.self, forKey: .action)
            replyText = try c.decodeIfPresent(String.self, forKey: .replyText)
            threads = try c.decodeIfPresent([SmsThread].self, forKey: .threads)
            threadId = try c.decodeIfPresent(String.self, forKey: .threadId)
            body = try c.decodeIfPresent(String.self, forKey: .body)
            callId = try c.decodeIfPresent(String.self, forKey: .callId)
            number = try c.decodeIfPresent(String.self, forKey: .number)
            contactName = try c.decodeIfPresent(String.self, forKey: .contactName)
            muted = try c.decodeIfPresent(Bool.self, forKey: .muted)
            contacts = try c.decodeIfPresent([ContactEntry].self, forKey: .contacts)
            query = try c.decodeIfPresent(String.self, forKey: .query)
            audioPort = try c.decodeIfPresent(Int.self, forKey: .audioPort)
            code = try c.decodeIfPresent(String.self, forKey: .code)
            msg = try c.decodeIfPresent(String.self, forKey: .msg)
            refSeq = try c.decodeIfPresent(UInt64.self, forKey: .refSeq)
        }
        func encode(to e: Encoder) throws {
            var c = e.container(keyedBy: CodingKeys.self)
            try c.encodeIfPresent(deviceId, forKey: .deviceId)
            try c.encodeIfPresent(pubKeyB64, forKey: .pubKeyB64)
            try c.encodeIfPresent(nonce, forKey: .nonce)
            try c.encodeIfPresent(pinTagB64, forKey: .pinTagB64)
            try c.encodeIfPresent(sigB64, forKey: .sigB64)
            try c.encodeIfPresent(certPem, forKey: .certPem)
            try c.encodeIfPresent(features, forKey: .features)
            try c.encodeIfPresent(ok, forKey: .ok)
            try c.encodeIfPresent(reason, forKey: .reason)
            try c.encodeIfPresent(kind, forKey: .kind)
            try c.encodeIfPresent(text, forKey: .text)
            try c.encodeIfPresent(imageB64, forKey: .imageB64)
            try c.encodeIfPresent(fileRef, forKey: .fileRef)
            try c.encodeIfPresent(originDeviceId, forKey: .originDeviceId)
            try c.encodeIfPresent(changeCount, forKey: .changeCount)
            try c.encodeIfPresent(ts, forKey: .ts)
            try c.encodeIfPresent(fileId, forKey: .fileId)
            try c.encodeIfPresent(name, forKey: .name)
            try c.encodeIfPresent(mime, forKey: .mime)
            try c.encodeIfPresent(sizeBytes, forKey: .sizeBytes)
            try c.encodeIfPresent(chunkSize, forKey: .chunkSize)
            try c.encodeIfPresent(totalChunks, forKey: .totalChunks)
            try c.encodeIfPresent(chunkIndex, forKey: .chunkIndex)
            try c.encodeIfPresent(offset, forKey: .offset)
            try c.encodeIfPresent(dataB64, forKey: .dataB64)
            try c.encodeIfPresent(sha256B64, forKey: .sha256B64)
            try c.encodeIfPresent(accept, forKey: .accept)
            try c.encodeIfPresent(url, forKey: .url)
            try c.encodeIfPresent(entry, forKey: .entry)
            try c.encodeIfPresent(notifId, forKey: .notifId)
            try c.encodeIfPresent(app, forKey: .app)
            try c.encodeIfPresent(title, forKey: .title)
            try c.encodeIfPresent(actions, forKey: .actions)
            try c.encodeIfPresent(replySupported, forKey: .replySupported)
            try c.encodeIfPresent(action, forKey: .action)
            try c.encodeIfPresent(replyText, forKey: .replyText)
            try c.encodeIfPresent(threads, forKey: .threads)
            try c.encodeIfPresent(threadId, forKey: .threadId)
            try c.encodeIfPresent(body, forKey: .body)
            try c.encodeIfPresent(callId, forKey: .callId)
            try c.encodeIfPresent(number, forKey: .number)
            try c.encodeIfPresent(contactName, forKey: .contactName)
            try c.encodeIfPresent(muted, forKey: .muted)
            try c.encodeIfPresent(contacts, forKey: .contacts)
            try c.encodeIfPresent(query, forKey: .query)
            try c.encodeIfPresent(audioPort, forKey: .audioPort)
            try c.encodeIfPresent(code, forKey: .code)
            try c.encodeIfPresent(msg, forKey: .msg)
            try c.encodeIfPresent(refSeq, forKey: .refSeq)
        }
    }

    static func make(_ type: MessageType, deviceId: String, seq: UInt64 = 0, payload: Payload = .init()) -> Envelope {
        Envelope(v: 1, type: type, deviceId: deviceId, seq: seq, payload: payload)
    }
}

struct FileRef: Codable, Equatable {
    var name: String
    var mime: String
    var sizeBytes: Int64
    var uri: String? // optional source URI for lazy upload on paste
}

struct BufferEntry: Codable, Identifiable, Equatable {
    var id: String
    var kind: String          // "text" | "image" | "fileRef"
    var text: String?
    var imageB64: String?
    var fileRef: FileRef?
    var originDeviceId: String?
    var ts: String?
}

struct SmsThread: Codable, Identifiable, Equatable {
    var id: String
    var peer: String
    var lastBody: String
    var ts: String
}

struct ContactEntry: Codable, Identifiable, Equatable, Hashable {
    var id: String
    var name: String
    var number: String
}

enum Wire {
    static let encoder = JSONEncoder()
    static let decoder = JSONDecoder()
}