import Foundation
import Network
import CryptoKit

/// CryptoKit-based secure channel layered over a WireConnection.
///
/// v1 secure-transport (substitutes for mTLS — see PROTOCOL.md).
/// - Each session: ephemeral X25519 key agreement; shared secret → HKDF → AES-GCM key.
/// - Handshake auth: each side signs `(deviceId || ecdhPub)` with its long-term Ed25519 key.
/// - The peer's long-term Ed25519 public key is pinned after pairing (Keychain).
/// - Envelopes: AES-GCM seal with random nonce per frame; combined = nonce + ct + tag.
/// - Replay protection handled at the envelope level (per-sender `seq`).
final class SecureChannel {
    private let conn: WireConnection
    private(set) var peerDeviceId: String = ""
    private(set) var peerEd25519PubB64: String = ""
    private var key: SymmetricKey?
    private var myEphemeral = Curve25519.KeyAgreement.PrivateKey()
    private var handshakeDone = false
    private var helloSent = false

    var onEnvelope: ((Envelope) -> Void)?
    var onClose: ((Error?) -> Void)?
    var onHandshakeComplete: ((String, String) -> Void)? // peerDeviceId, peerEd25519PubB64

    struct HandshakeHello: Codable {
        let deviceId: String
        let ed25519PubB64: String
        let ecdhPubB64: String
        let sigB64: String
        let features: [String]?
    }

    enum ChannelError: Error { case badHello, badSig, missingPeerKey, crypto }

    init(_ conn: WireConnection) {
        self.conn = conn
        self.conn.onFrame = { [weak self] body in self?.handle(body: body) }
        self.conn.onClose = { [weak self] err in self?.onClose?(err) }
    }

    func start() {
        conn.onReady = { [weak self] in
            self?.sendHello()
        }
        conn.start()
    }

    private func sendHello() {
        guard !helloSent else { return }
        helloSent = true
        let id = DeviceIdentity.shared
        let ecdhPub = myEphemeral.publicKey.rawRepresentation
        let ed25519Pub = id.publicKeyB64
        let toSign = (id.deviceId.data(using: .utf8) ?? Data()) + ecdhPub
        let sig = (try? id.sign(toSign)) ?? Data()
        let hello = HandshakeHello(
            deviceId: id.deviceId,
            ed25519PubB64: ed25519Pub,
            ecdhPubB64: ecdhPub.base64EncodedString(),
            sigB64: sig.base64EncodedString(),
            features: ["notif", "sms", "call", "buffer"]
        )
        let body = (try? Wire.encoder.encode(hello)) ?? Data()
        Log.note("sendHello: deviceId=\(id.deviceId.prefix(12)) ecdhPub=\(ecdhPub.count)B ed25519Pub=\(ed25519Pub.prefix(12))")
        conn.sendFrame(body)
    }

    private func handle(body: Data) {
        Log.note("frame received: \(body.count) bytes, handshakeDone=\(handshakeDone)")
        if handshakeDone {
            decryptEnvelope(body)
        } else {
            handleHello(body)
        }
    }

    private func handleHello(_ body: Data) {
        guard let hello = try? Wire.decoder.decode(HandshakeHello.self, from: body) else {
            Log.err("secure channel: bad hello"); teardown(); return
        }
        let id = DeviceIdentity.shared
        guard let peerEcdhPubData = Data(base64Encoded: hello.ecdhPubB64),
              let peerEd25519PubData = Data(base64Encoded: hello.ed25519PubB64),
              let peerEd25519 = try? Curve25519.Signing.PublicKey(rawRepresentation: peerEd25519PubData),
              let sig = Data(base64Encoded: hello.sigB64) else {
            Log.err("secure channel: malformed hello fields — ecdhPub=\(hello.ecdhPubB64.count) ed25519Pub=\(hello.ed25519PubB64.prefix(20))"); teardown(); return
        }
        Log.note("handleHello: peer=\(hello.deviceId.prefix(12)) ecdhPub=\(peerEcdhPubData.count)B ed25519Pub=\(peerEd25519PubData.count)B")
        let signed = (hello.deviceId.data(using: .utf8) ?? Data()) + peerEcdhPubData
        guard peerEd25519.isValidSignature(sig, for: signed) else {
            Log.err("secure channel: bad ed25519 sig on hello"); teardown(); return
        }
        Log.note("secure channel: ed25519 signature verified ✓")
        guard let peerEcdhPub = try? Curve25519.KeyAgreement.PublicKey(rawRepresentation: peerEcdhPubData) else {
            teardown(); return
        }
        let shared: SharedSecret
        do {
            shared = try myEphemeral.sharedSecretFromKeyAgreement(with: peerEcdhPub)
        } catch {
            Log.err("ecdh: \(error)"); teardown(); return
        }
        // Salt must be deterministic across both sides. Use lexicographic sort of
        // the two device IDs so both sides derive the same salt regardless of who initiated.
        let saltParts = [id.deviceId, hello.deviceId].sorted()
        let salt = (saltParts[0] + saltParts[1]).data(using: .utf8) ?? Data()
        let info = "masync-v1".data(using: .utf8)!
        let derived = shared.hkdfDerivedSymmetricKey(using: SHA256.self,
                                                    salt: salt,
                                                    sharedInfo: info,
                                                    outputByteCount: 32)
        self.key = derived
        self.peerDeviceId = hello.deviceId
        self.peerEd25519PubB64 = hello.ed25519PubB64
        self.handshakeDone = true
        Log.note("secure channel: handshake complete, peer=\(hello.deviceId.prefix(12))")
        onHandshakeComplete?(hello.deviceId, hello.ed25519PubB64)
        if !helloSent { sendHello() }
    }

    private func decryptEnvelope(_ body: Data) {
        guard let key = key else { Log.err("decrypt: no session key"); return }
        guard let box = try? AES.GCM.SealedBox(combined: body) else {
            Log.err("decrypt: failed to construct sealed box from \(body.count) bytes"); return
        }
        guard let plain = try? AES.GCM.open(box, using: key) else {
            Log.err("aes-gcm open failed (\(body.count) bytes)"); return
        }
        Log.note("decrypted \(plain.count) bytes OK")
        guard let env = try? Wire.decoder.decode(Envelope.self, from: plain) else {
            Log.err("envelope decode failed post-decrypt"); return
        }
        Log.note("decoded envelope type=\(env.type.rawValue)")
        onEnvelope?(env)
    }

    func send(_ env: Envelope) {
        guard let key = key, handshakeDone else {
            Log.err("send before handshake"); return
        }
        guard let plain = try? Wire.encoder.encode(env) else { return }
        guard let sealed = try? AES.GCM.seal(plain, using: key),
              let combined = sealed.combined else { return }
        conn.sendFrame(combined)
    }

    private func teardown() { conn.stop(); onClose?(ChannelError.badHello) }
    func stop() { conn.stop() }
}