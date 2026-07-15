import Foundation

/// Universal copy-paste buffer store. v1 stub: appends entries to an in-memory ring
/// (last 200). TODO Phase 3: persist via SwiftData/Core Data, expose history popover,
/// dedup by content hash, expose search.
final class BufferStore {
    private var entries: [BufferEntry] = []
    private let cap = 200

    func append(_ env: Envelope) {
        guard let e = env.payload.entry else { return }
        // dedup by content (text or hash of imageB64)
        if let existing = entries.first(where: { sameContent($0, e) }) {
            entries.removeAll { $0 == existing }
        }
        entries.insert(e, at: 0)
        if entries.count > cap { entries.removeLast(entries.count - cap) }
    }

    private func sameContent(_ a: BufferEntry, _ b: BufferEntry) -> Bool {
        if a.kind != b.kind { return false }
        switch a.kind {
        case "text": return a.text == b.text
        case "image": return a.imageB64 == b.imageB64
        case "fileRef": return a.fileRef?.name == b.fileRef?.name && a.fileRef?.sizeBytes == b.fileRef?.sizeBytes
        default: return false
        }
    }

    func snapshot() -> [BufferEntry] { entries }
}