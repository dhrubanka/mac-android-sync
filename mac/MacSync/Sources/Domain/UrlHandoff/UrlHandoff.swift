import Foundation
import AppKit

final class UrlHandoff {
    func open(_ env: Envelope) {
        guard let s = env.payload.url, let url = URL(string: s),
              url.scheme == "http" || url.scheme == "https" else { return }
        NSWorkspace.shared.open(url)
        Task { @MainActor in
            DeviceManager.shared.transfers.insert(.init(id: UUID().uuidString, kind: .url, name: s,
                                                        bytesTotal: 0, bytesDone: 0, state: .done,
                                                        ts: Date(), peerName: env.deviceId), at: 0)
        }
    }
}