import Foundation

/// Stores the local device's Ed25519 private/public keys and pinned peer metadata
/// in a file under ~/Library/Application Support/MacSync/ with 0600 permissions.
///
/// We use file-based storage instead of Keychain because the app is ad-hoc signed
/// (no stable code identity), so Keychain prompts for the login password on every
/// launch. FileVault still encrypts these files at rest.
final class KeychainStore {
    static let shared = KeychainStore()

    private let directory: URL
    private let identityFile: URL
    private let peersFile: URL

    private init() {
        let fm = FileManager.default
        let appSupport = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fm.homeDirectoryForCurrentUser
        directory = appSupport.appendingPathComponent("MacSync", isDirectory: true)
        identityFile = directory.appendingPathComponent("identity.bin", isDirectory: false)
        peersFile = directory.appendingPathComponent("peers.json", isDirectory: false)
        try? fm.createDirectory(at: directory, withIntermediateDirectories: true)
        // Restrict to owner-only access
        try? fm.setAttributes([.posixPermissions: 0o700], ofItemAtPath: directory.path)
    }

    // MARK: - Identity keypair (priv 32B || pub 32B = 64B)

    func loadIdentity() -> (priv: Data, pub: Data)? {
        guard let raw = try? Data(contentsOf: identityFile), raw.count >= 64 else { return nil }
        let priv = raw.subdata(in: 0..<32)
        let pub = raw.subdata(in: 32..<64)
        return (priv, pub)
    }

    @discardableResult
    func saveIdentity(priv: Data, pub: Data) -> Bool {
        let combined = priv + pub
        do {
            try combined.write(to: identityFile, options: [.atomic])
            try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: identityFile.path)
            return true
        } catch {
            Log.err("saveIdentity: \(error)")
            return false
        }
    }

    // MARK: - Pinned peer metadata

    func pinCert(deviceId: String, pem: String) {
        // Stored as part of peers file in DeviceManager; this is a no-op stub
        // to preserve the existing API surface.
    }

    func pinnedCert(deviceId: String) -> String? { nil }

    func unpin(deviceId: String) {
        // Handled by DeviceManager removing the peer from pairedPeers and saving.
    }

    func savePeerMeta(_ meta: Data, deviceId: String) {
        // Inline-stored in peers.json via DeviceManager; no-op here.
    }

    func loadPeerMeta(deviceId: String) -> Data? { nil }
}