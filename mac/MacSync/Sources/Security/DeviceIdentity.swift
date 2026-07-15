import Foundation
import CryptoKit
import Security

/// Per-device Ed25519 identity, generated on first launch and persisted in Keychain.
/// For pairing we also keep a self-signed X.509 cert used for mTLS.
final class DeviceIdentity {
    static let shared = DeviceIdentity()

    private(set) var deviceId: String = ""          // UUIDv7-hex sans dashes
    private(set) var deviceName: String = ""         // hostname-like friendly name
    private(set) var priv: Curve25519.Signing.PrivateKey!
    private(set) var pub: Curve25519.Signing.PublicKey!

    func ensure() {
        if let (privRaw, pubRaw) = KeychainStore.shared.loadIdentity(),
           let priv = try? Curve25519.Signing.PrivateKey(rawRepresentation: privRaw),
           let pub = try? Curve25519.Signing.PublicKey(rawRepresentation: pubRaw) {
            self.priv = priv
            self.pub = pub
            self.deviceId = prefsDeviceId() ?? newDeviceId()
            self.deviceName = prefsDeviceName() ?? defaultName()
            return
        }
        let k = Curve25519.Signing.PrivateKey()
        self.priv = k
        self.pub = k.publicKey
        KeychainStore.shared.saveIdentity(priv: k.rawRepresentation, pub: k.publicKey.rawRepresentation)
        self.deviceId = newDeviceId()
        self.deviceName = defaultName()
        UserDefaults.standard.set(deviceId, forKey: "deviceId")
        UserDefaults.standard.set(deviceName, forKey: "deviceName")
    }

    private func prefsDeviceId() -> String? { UserDefaults.standard.string(forKey: "deviceId") }
    private func prefsDeviceName() -> String? { UserDefaults.standard.string(forKey: "deviceName") }
    private func newDeviceId() -> String {
        // UUIDv7-ish: just use UUID + time prefix (hex, no dashes). Fine for personal use.
        let ts = String(Int(Date().timeIntervalSince1970 * 1000), radix: 16)
        return ts + String(UInt64.random(in: 1...UInt64.max), radix: 16)
    }
    private func defaultName() -> String {
        let h = Host.current().localizedName ?? "Mac"
        return "Mac-\(h.split(separator: ".").first.map(String.init)?.suffix(6) ?? "")"
    }

    func sign(_ data: Data) throws -> Data { try priv.signature(for: data) }
    func verify(_ sig: Data, of data: Data, publicKeyB64: String) -> Bool {
        guard let pubRaw = Data(base64Encoded: publicKeyB64),
              let pk = try? Curve25519.Signing.PublicKey(rawRepresentation: pubRaw) else { return false }
        return pk.isValidSignature(sig, for: data)
    }
    var publicKeyB64: String { pub.rawRepresentation.base64EncodedString() }
}