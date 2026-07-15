import Foundation
import Network

/// Length-prefixed framed-byte transport over an NWConnection.
/// Carries 4-byte BE length + body. Crypto envelope vs plaintext JSON is decided
/// by the layer above (SecureChannel).
final class WireConnection {
    let raw: NWConnection
    let isServerSide: Bool
    private var receiveBuffer = Data()
    private var running = false
    private let queue = DispatchQueue(label: "masync.conn", qos: .userInitiated)

    var onFrame: ((Data) -> Void)?
    var onClose: ((Error?) -> Void)?
    var onReady: (() -> Void)?

    init(_ raw: NWConnection, isServerSide: Bool) {
        self.raw = raw
        self.isServerSide = isServerSide
    }

    func start() {
        running = true
        raw.stateUpdateHandler = { [weak self] st in
            switch st {
            case .ready:
                self?.onReady?()
                self?.loopReceive()
            case .failed(let err):
                self?.onClose?(err); self?.running = false
            case .cancelled:
                self?.onClose?(nil); self?.running = false
            default: break
            }
        }
        raw.start(queue: queue)
    }

    func stop() {
        running = false
        raw.cancel()
    }

    func sendFrame(_ body: Data) {
        var d = Data(capacity: body.count + 4)
        withUnsafeBytes(of: UInt32(body.count).bigEndian) { d.append(contentsOf: $0) }
        d.append(body)
        raw.send(content: d, completion: .contentProcessed { err in
            if let err = err { Log.err("send frame: \(err)") }
        })
    }

    private func loopReceive() {
        guard running else { Log.note("loopReceive: not running, abort"); return }
        Log.note("loopReceive: waiting for data…")
        raw.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, ctx, isComplete, err in
            guard let self = self else { return }
            Log.note("recv callback: data=\(data?.count ?? 0)B complete=\(isComplete) err=\(err.map { String(describing: $0) } ?? "nil")")
            if let err = err { Log.err("recv error: \(err)"); self.onClose?(err); self.running = false; return }
            if let data = data, !data.isEmpty {
                self.receiveBuffer.append(data)
                self.parse()
            }
            if isComplete { Log.note("recv: isComplete=true — connection closing"); self.onClose?(nil); self.running = false; return }
            self.loopReceive()
        }
    }

    private func parse() {
        while running {
            guard receiveBuffer.count >= 4 else { return }
            // Read 4-byte BE length without subdata (safer — avoids Data representation traps)
            let b0 = UInt32(receiveBuffer[receiveBuffer.startIndex])
            let b1 = UInt32(receiveBuffer[receiveBuffer.startIndex + 1])
            let b2 = UInt32(receiveBuffer[receiveBuffer.startIndex + 2])
            let b3 = UInt32(receiveBuffer[receiveBuffer.startIndex + 3])
            let length = Int((b0 << 24) | (b1 << 16) | (b2 << 8) | b3)
            guard length > 0, length <= Frame.maxFrame else {
                Log.err("frame length invalid \(length)")
                stop(); return
            }
            guard receiveBuffer.count >= 4 + length else { return }
            let body = receiveBuffer.subdata(in: (receiveBuffer.startIndex + 4)..<(receiveBuffer.startIndex + 4 + length))
            receiveBuffer.removeFirst(4 + length)
            Log.note("parse: dispatching frame \(body.count)B, buffer remaining \(receiveBuffer.count)B")
            onFrame?(body)
        }
    }
}