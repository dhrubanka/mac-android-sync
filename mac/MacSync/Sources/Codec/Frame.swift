import Foundation

/// Length-prefixed JSON framing over a stream. 4-byte BE length + UTF-8 JSON envelope.
enum Frame {
    static func encode(_ env: Envelope) throws -> Data {
        let body = try Wire.encoder.encode(env)
        var d = Data(capacity: body.count + 4)
        withUnsafeBytes(of: UInt32(body.count).bigEndian) { d.append(contentsOf: $0) }
        d.append(body)
        return d
    }

    enum DecodeError: Error { case truncated, malformed, oversized(Int) }
    static let maxFrame: Int = 16 * 1024 * 1024 // 16 MiB guard

    /// Streams one envelope from `buffer`. Returns the number of consumed bytes
    /// if a full frame was present, else nil. Throws on bad length.
    static func decode(_ data: Data) throws -> (Envelope, Int)? {
        guard data.count >= 4 else { return nil }
        let lenBE: UInt32 = data.subdata(in: 0..<4).withUnsafeBytes { $0.load(as: UInt32.self) }
        let length = Int(UInt32(bigEndian: lenBE))
        if length <= 0 || length > maxFrame { throw DecodeError.oversized(length) }
        guard data.count >= 4 + length else { return nil }
        let body = data.subdata(in: 4..<(4 + length))
        let env = try Wire.decoder.decode(Envelope.self, from: body)
        return (env, 4 + length)
    }
}