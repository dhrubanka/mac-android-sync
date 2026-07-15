import Foundation
import Network

/// NsdManager-equivalent on macOS: NWBrowser scoped to `_masync._tcp`.
/// Used for peers the Mac might *initiate* to (we usually listen, but this helps
/// the UI list live peers on the network). mTLS verification stays pinned regardless.
final class Discovery {
    private var browser: NWBrowser?
    private let queue = DispatchQueue(label: "masync.discovery")

    /// Discovered-or-lost peers. Key is service name; values are host candidates.
    var onPeerChanged: ((Set<String>) -> Void)?
    private(set) var peers: Set<String> = []

    func start() {
        let descriptor = NWBrowser.Descriptor.bonjour(type: "_masync._tcp", domain: nil)
        let browser = NWBrowser(for: descriptor, using: .tcp)
        browser.browseResultsChangedHandler = { [weak self] results, _ in
            guard let self = self else { return }
            let names = Set(results.compactMap { result -> String? in
                if case let .service(name, _, _, _) = result.endpoint { return name }
                return nil
            })
            self.peers = names
            self.onPeerChanged?(names)
        }
        browser.stateUpdateHandler = { st in
            switch st {
            case .failed(let err): Log.err("discovery: \(err)"); break
            default: break
            }
        }
        browser.start(queue: queue)
        self.browser = browser
    }

    func stop() { browser?.cancel(); browser = nil }
}