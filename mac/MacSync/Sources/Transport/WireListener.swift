import Foundation
import Network
import CryptoKit
import Security

/// The Mac side listens for inbound Android connections (Android inbound reachability is unreliable).
/// Uses Network.framework NWListener with a Bonjour service advertisement so Android can find us via NsdManager.
final class WireListener {
    private var listener: NWListener?
    private let port: UInt16
    private let queue = DispatchQueue(label: "masync.listener", qos: .userInitiated)

    /// Called for each inbound TCP/TLS connection. The handler is responsible for upgrading
    /// through pairing or mTLS and routing envelopes via the DeviceManager.
    var onConnection: ((NWConnection) -> Void)?

    init(port: UInt16) { self.port = port }

    func start() throws {
        let parameters = NWParameters.tcp
        parameters.acceptLocalOnly = false
        let listener = try NWListener(using: parameters, on: NWEndpoint.Port(rawValue: port)!)
        listener.service = NWListener.Service(name: DeviceIdentity.shared.deviceName,
                                              type: "_masync._tcp")
        listener.newConnectionHandler = { [weak self] conn in
            self?.onConnection?(conn)
        }
        listener.stateUpdateHandler = { st in
            switch st {
            case .ready: Log.note("listener ready on \(self.port)")
            case .failed(let err): Log.err("listener: \(err)")
            default: break
            }
        }
        listener.start(queue: queue)
        self.listener = listener
    }

    func stop() {
        listener?.cancel()
        listener = nil
    }
}