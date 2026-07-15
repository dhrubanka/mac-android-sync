import Foundation
import AppKit
import Combine
import UniformTypeIdentifiers

/// Watches `NSPasteboard.changeCount` (polled every 500 ms — no KVO exists) and writes
/// incoming ClipboardSync envelopes back to the system pasteboard.
/// Echo suppression: after writing a remote clip, suppress our next changeCount emission
/// whose count matches the one we wrote.
final class ClipboardSync {
    private var lastCount: Int = 0
    private var suppressCount: Int? = nil
    private var timer: DispatchSourceTimer?

    /// Called when a local change was observed and an outbound env should be sent.
    var onLocalChange: ((Envelope) -> Void)?
    /// Hook used by inbound path. Wired in DeviceManager.
    var onIncoming: ((Envelope) -> Void)?

    init() {
        lastCount = NSPasteboard.general.changeCount
    }

    func start(_ onEnv: @escaping (Envelope) -> Void) {
        self.onLocalChange = { env in onEnv(env) }
        let t = DispatchSource.makeTimerSource(queue: .global(qos: .utility))
        t.schedule(deadline: .now() + .milliseconds(500), repeating: .milliseconds(500))
        t.setEventHandler { [weak self] in self?.poll() }
        t.resume()
        timer = t
    }

    private func poll() {
        let pb = NSPasteboard.general
        let cur = pb.changeCount
        guard cur != lastCount else { return }
        lastCount = cur
        if let suppress = suppressCount, cur == suppress { suppressCount = nil; return }
        guard let env = readLocal() else { return }
        onLocalChange?(env)
    }

    /// Reads the current pasteboard into an outbound ClipboardSync envelope.
    private func readLocal() -> Envelope? {
        let pb = NSPasteboard.general
        let id = DeviceIdentity.shared.deviceId
        var p = Envelope.Payload()
        p.originDeviceId = id
        p.changeCount = UInt64(pb.changeCount & 0xFFFF_FFFF)
        p.ts = ISO8601DateFormatter().string(from: Date())

        if let url = pb.string(forType: .fileURL)?.removingPercentEncoding.flatMap(URL.init(string:)),
           FileManager.default.fileExists(atPath: url.path) {
            let attrs = (try? FileManager.default.attributesOfItem(atPath: url.path)) ?? [:]
            let size = (attrs[.size] as? NSNumber)?.int64Value ?? 0
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
            p.kind = "fileRef"
            p.fileRef = FileRef(name: url.lastPathComponent, mime: mime, sizeBytes: size, uri: url.absoluteString)
            return .make(.clipboardSync, deviceId: id, payload: p)
        }
        if let png = pb.data(forType: .png) ?? pb.data(forType: .tiff) {
            p.kind = "image"
            p.imageB64 = png.base64EncodedString()
            return .make(.clipboardSync, deviceId: id, payload: p)
        }
        if let s = pb.string(forType: .string), !s.isEmpty {
            p.kind = "text"
            p.text = s
            return .make(.clipboardSync, deviceId: id, payload: p)
        }
        return nil
    }

    /// Public trigger for "Sync now" menu action.
    func broadcastNow() {
        if let env = readLocal() { onLocalChange?(env) }
    }

    /// Called from DeviceManager when a ClipboardSync envelope arrives.
    func receive(_ env: Envelope, from peerId: String) {
        guard let kind = env.payload.kind else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        switch kind {
        case "text":
            if let t = env.payload.text { pb.setString(t, forType: .string) }
            logTransfer(.clipboard, name: "text clip", bytes: Int64(env.payload.text?.count ?? 0), peer: peerId)
        case "image":
            if let s = env.payload.imageB64, let d = Data(base64Encoded: s) {
                pb.setData(d, forType: .png)
                logTransfer(.clipboard, name: "image clip", bytes: Int64(d.count), peer: peerId)
            }
        case "fileRef":
            if let ref = env.payload.fileRef {
                // Mark in transfer log; lazy upload triggers when this Mac pastes (handled elsewhere).
                logTransfer(.clipboard, name: ref.name, bytes: ref.sizeBytes, peer: peerId)
            }
        default: break
        }
        suppressCount = pb.changeCount
    }

    private func logTransfer(_ kind: TransferRecord.Kind, name: String, bytes: Int64, peer: String) {
        Task { @MainActor in
            DeviceManager.shared.transfers.insert(.init(id: UUID().uuidString, kind: kind, name: name,
                                                        bytesTotal: bytes, bytesDone: bytes,
                                                        state: .done, ts: Date(), peerName: peer), at: 0)
        }
    }
}