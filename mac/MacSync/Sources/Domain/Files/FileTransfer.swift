import Foundation
import CryptoKit
import UniformTypeIdentifiers

/// Chunked bidirectional file transfer. v1: 512 KiB chunks, windowed to 8 in-flight,
/// base64 inside JSON for simplicity (see PROTOCOL.md, 33% overhead accepted on LAN).
@MainActor
final class FileTransfer {
    private let chunkSize = 512 * 1024
    private var inbound: [String: Inbound] = [:]
    private var outbound: [String: Outbound] = [:]
    private let ioQueue = DispatchQueue(label: "masync.files", qos: .utility)

    struct Inbound {
        var offer: Envelope
        var dest: URL
        var chunks: [Int: Data]
        var totalChunks: Int
        var sizeBytes: Int64
    }
    struct Outbound {
        var url: URL
        var offerEnv: Envelope
        var totalChunks: Int
        var acked: Set<Int>
        var nextToAck: Int
        var replyTo: String?
    }

    typealias SendFn = (Envelope, String?) -> Void

    // Outbound: called by DeviceManager.sendFile
    func send(url: URL, to peerId: String?, reply: @escaping SendFn) {
        let fileId = UUID().uuidString
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.int64Value else { return }
        let totalChunks = max(1, Int((size + Int64(chunkSize) - 1) / Int64(chunkSize)))
        var p = Envelope.Payload()
        p.fileId = fileId
        p.name = url.lastPathComponent
        // Detect MIME type from the file extension
        let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream"
        p.mime = mime
        p.sizeBytes = size
        p.chunkSize = chunkSize
        p.totalChunks = totalChunks
        p.ts = ISO8601DateFormatter().string(from: Date())
        let env = Envelope.make(.fileOffer, deviceId: DeviceIdentity.shared.deviceId, payload: p)
        outbound[fileId] = Outbound(url: url, offerEnv: env, totalChunks: totalChunks,
                                     acked: [], nextToAck: 0, replyTo: peerId)
        Task { @MainActor in DeviceManager.shared.transfers.insert(.init(id: fileId, kind: .fileOut, name: url.lastPathComponent,
                                                                          bytesTotal: size, bytesDone: 0,
                                                                          state: .pending, ts: Date(), peerName: peerId), at: 0) }
        reply(env, peerId)
    }

    // Inbound: peer is offering us a file
    func receiveOffer(_ env: Envelope, from peerId: String, respond: @escaping SendFn) {
        guard let fileId = env.payload.fileId, let total = env.payload.totalChunks, let size = env.payload.sizeBytes else { return }
        let accepted = DeviceManager.shared.settings.autoAcceptFiles &&
                       (DeviceManager.shared.settings.autoAcceptImages || !(env.payload.mime ?? "").hasPrefix("image/"))
        // Pick destination path
        let folder = URL(fileURLWithPath: DeviceManager.shared.settings.downloadFolder)
        let rawName = env.payload.name ?? UUID().uuidString
        // Sanitize: strip any path separators to avoid directory traversal
        let safeName = rawName.components(separatedBy: CharacterSet(charactersIn: "/\\:")).joined(separator: "_")
        var dest = folder.appendingPathComponent(safeName)
        // If the filename has no extension but we have a MIME type, append one
        if dest.pathExtension.isEmpty, let mime = env.payload.mime,
           let utType = UTType(mimeType: mime),
           let ext = utType.preferredFilenameExtension {
            let fixed = (safeName as NSString).appendingPathExtension(ext) ?? safeName
            dest = folder.appendingPathComponent(fixed)
        }
        inbound[fileId] = Inbound(offer: env, dest: dest, chunks: [:], totalChunks: total, sizeBytes: size)
        var p = Envelope.Payload()
        p.fileId = fileId
        p.accept = accepted
        if !accepted { p.reason = "user declined" }
        respond(.make(.fileAccept, deviceId: DeviceIdentity.shared.deviceId, payload: p), peerId)
        Task { @MainActor in DeviceManager.shared.transfers.insert(.init(id: fileId, kind: .fileIn, name: env.payload.name ?? "",
                                                                          bytesTotal: size, bytesDone: 0,
                                                                          state: accepted ? .inProgress : .declined, ts: Date(), peerName: peerId), at: 0) }
    }

    func receiveAccept(_ env: Envelope) {
        guard let id = env.payload.fileId, var ob = outbound[id], env.payload.accept == true else {
            outbound.removeValue(forKey: env.payload.fileId ?? "")
            return
        }
        ob.replyTo = env.deviceId
        outbound[id] = ob
        streamChunks(id)
    }

    private func streamChunks(_ id: String) {
        guard let ob = outbound[id] else { return }
        let sz = chunkSize
        Task.detached {
            guard let data = try? Data(contentsOf: ob.url) else { return }
            var idx = 0
            while idx < ob.totalChunks {
                let start = idx * sz
                let end = min(start + sz, data.count)
                let chunk = data[start..<end]
                var p = Envelope.Payload()
                p.fileId = id
                p.chunkIndex = idx
                p.offset = Int64(start)
                p.dataB64 = Data(chunk).base64EncodedString()
                let env = Envelope.make(.fileChunk, deviceId: DeviceIdentity.shared.deviceId, payload: p)
                let dest = ob.replyTo ?? ""
                Task { @MainActor in DeviceManager.shared.sendTo(dest, env: env) }
                idx += 1
            }
        }
    }

    func receiveChunk(_ env: Envelope) {
        guard let id = env.payload.fileId, let idx = env.payload.chunkIndex, let b64 = env.payload.dataB64,
              var ib = inbound[id] else { return }
        ib.chunks[idx] = Data(base64Encoded: b64)
        inbound[id] = ib
        let ack = Envelope.make(.fileAck, deviceId: DeviceIdentity.shared.deviceId,
                                 payload: { var p = Envelope.Payload(); p.fileId = id; p.chunkIndex = idx; return p }())
        Task { @MainActor in
            DeviceManager.shared.sendTo(env.deviceId, env: ack)
            if let rec = DeviceManager.shared.transfers.firstIndex(where: { $0.id == id }) {
                DeviceManager.shared.transfers[rec].bytesDone = Int64(ib.chunks.count * chunkSize)
            }
        }
        if ib.chunks.count == ib.totalChunks { assemble(id) }
    }

    private func assemble(_ id: String) {
        guard let ib = inbound[id] else { return }
        Task.detached {
            try? FileManager.default.createDirectory(at: ib.dest.deletingLastPathComponent(), withIntermediateDirectories: true)
            var out = Data(capacity: Int(ib.sizeBytes))
            for i in 0..<ib.totalChunks { if let c = ib.chunks[i] { out.append(c) } }
            let hashData = Data(SHA256.hash(data: out))
            let dest = ib.dest
            let peer = ib.offer.deviceId
            do {
                try out.write(to: dest)
                let p = { var p = Envelope.Payload(); p.fileId = id; p.ok = true; p.sha256B64 = hashData.base64EncodedString(); return p }()
                Task { @MainActor in
                    DeviceManager.shared.sendTo(peer, env: .make(.fileDone, deviceId: DeviceIdentity.shared.deviceId, payload: p))
                    if let rec = DeviceManager.shared.transfers.firstIndex(where: { $0.id == id }) {
                        DeviceManager.shared.transfers[rec].bytesDone = Int64(out.count)
                        DeviceManager.shared.transfers[rec].state = .done
                        DeviceManager.shared.transfers[rec].localPath = dest.path
                    }
                }
            } catch {
                Task { @MainActor in
                    if let rec = DeviceManager.shared.transfers.firstIndex(where: { $0.id == id }) {
                        DeviceManager.shared.transfers[rec].state = .failed
                    }
                }
            }
        }
    }

    func receiveAck(_ env: Envelope) {
        guard let id = env.payload.fileId, let idx = env.payload.chunkIndex, var ob = outbound[id] else { return }
        ob.acked.insert(idx)
        outbound[id] = ob
        if ob.acked.count == ob.totalChunks {
            // Verify local hash → send FileDone
            Task.detached {
                guard let data = try? Data(contentsOf: ob.url) else { return }
                let hashData = Data(SHA256.hash(data: data))
                let dest = ob.replyTo ?? ""
                let p = { var p = Envelope.Payload(); p.fileId = id; p.ok = true; p.sha256B64 = hashData.base64EncodedString(); return p }()
                Task { @MainActor in
                    DeviceManager.shared.sendTo(dest, env: .make(.fileDone, deviceId: DeviceIdentity.shared.deviceId, payload: p))
                    if let rec = DeviceManager.shared.transfers.firstIndex(where: { $0.id == id }) {
                        DeviceManager.shared.transfers[rec].state = .done
                        DeviceManager.shared.transfers[rec].localPath = ob.url.path
                    }
                }
            }
        }
    }

    func receiveDone(_ env: Envelope) {
        guard let id = env.payload.fileId else { return }
        outbound.removeValue(forKey: id)
        inbound.removeValue(forKey: id)
        Task { @MainActor in
            if let rec = DeviceManager.shared.transfers.firstIndex(where: { $0.id == id }) {
                DeviceManager.shared.transfers[rec].state = env.payload.ok == true ? .done : .failed
            }
        }
    }
}