import AVFoundation
import Foundation
import Network

/**
 * Streams Mac mic / speaker audio to/from the Android device over a secondary
 * TCP socket during a call audio handoff.
 *
 * Audio format on the wire is 16 kHz, mono, 16-bit signed PCM, length-prefixed
 * with 4 bytes big-endian. The Mac runs an NWListener on port 47192, and the
 * Android side initiates the TCP connection.
 */
final class CallAudio {
    static let shared = CallAudio()

    private let queue = DispatchQueue(label: "com.masync.CallAudio", qos: .userInteractive)
    private let targetFormat = AVAudioFormat(commonFormat: .pcmFormatInt16,
                                             sampleRate: 16000,
                                             channels: 1,
                                             interleaved: true)!

    private var engine: AVAudioEngine?
    private var converter: AVAudioConverter?
    private var playerConverter: AVAudioConverter?
    private var playerNode: AVAudioPlayerNode?
    private var listener: NWListener?
    private var connection: NWConnection?
    private var isRunning = false

    private init() {}

    func start(port: UInt16) {
        Log.note("CallAudio: start requested on port \(port)")
        queue.async { [weak self] in
            self?.stopInternal()
            self?.startListener(port: port)
            self?.startEngine()
        }
    }

    func stop() {
        Log.note("CallAudio: stop requested")
        queue.async { [weak self] in
            self?.stopInternal()
        }
    }

    private func stopInternal() {
        isRunning = false
        engine?.inputNode.removeTap(onBus: 0)
        engine?.stop()
        playerNode?.stop()
        engine = nil
        playerNode = nil
        converter = nil
        listener?.cancel()
        listener = nil
        connection?.cancel()
        connection = nil
    }

    // MARK: - NWListener (accepts Android's audio connection)

    private func startListener(port: UInt16) {
        do {
            let params = NWParameters.tcp
            let listener = try NWListener(using: params, on: NWEndpoint.Port(integerLiteral: port))
            self.listener = listener
            listener.stateUpdateHandler = { [weak self] state in
                switch state {
                case .ready:
                    Log.note("CallAudio: listener ready on port \(port)")
                    self?.isRunning = true
                case .failed(let err):
                    Log.err("CallAudio: listener failed: \(err)")
                default: break
                }
            }
            listener.newConnectionHandler = { [weak self] conn in
                Log.note("CallAudio: Android audio connection accepted")
                self?.listener?.cancel()
                self?.connection = conn
                conn.stateUpdateHandler = { state in
                    Log.note("CallAudio: connection state \(state)")
                    if case .failed(let err) = state {
                        Log.err("CallAudio: connection failed: \(err)")
                    }
                }
                conn.start(queue: self?.queue ?? .global())
                self?.readFrameLength(conn)
            }
            listener.start(queue: queue)
        } catch {
            Log.err("CallAudio: cannot create listener on port \(port): \(error)")
        }
    }

    private func readFrameLength(_ conn: NWConnection) {
        conn.receive(minimumIncompleteLength: 4, maximumLength: 4) { [weak self] data, _, isComplete, error in
            guard let self = self else { return }
            if let error = error { Log.err("CallAudio: recv length error: \(error)"); return }
            guard let data = data, data.count == 4 else {
                if isComplete { Log.note("CallAudio: peer disconnected (eof in length)"); self.stop() }
                return
            }
            let length = data.withUnsafeBytes { $0.load(as: UInt32.self) }.bigEndian
            self.readFrameBody(conn, length: Int(length))
        }
    }

    private func readFrameBody(_ conn: NWConnection, length: Int) {
        conn.receive(minimumIncompleteLength: length, maximumLength: length) { [weak self] data, _, isComplete, error in
            guard let self = self else { return }
            if let error = error { Log.err("CallAudio: recv body error: \(error)"); return }
            guard let data = data, data.count == length else {
                if isComplete { Log.note("CallAudio: peer disconnected (eof in body)"); self.stop() }
                return
            }
            self.play(data: data)
            if !isComplete { self.readFrameLength(conn) }
        }
    }

    // MARK: - AVAudioEngine (mic capture + PCM playback)

    private func startEngine() {
        // On macOS 13, mic permission is handled by TCC — the system prompts
        // automatically when AVAudioEngine accesses the input node.
        let engine = AVAudioEngine()
        self.engine = engine

        let input = engine.inputNode
        let outputFormat = engine.mainMixerNode.outputFormat(forBus: 0)
        do {
            try input.setVoiceProcessingEnabled(true)
            Log.note("CallAudio: voice processing enabled")
        } catch {
            Log.err("CallAudio: voice processing unavailable: \(error)")
        }

        // Player must be at the hardware output format, NOT 16kHz — otherwise
        // the voice processor fails with -10875 (format mismatch).
        let player = AVAudioPlayerNode()
        playerNode = player
        engine.attach(player)
        engine.connect(player, to: engine.mainMixerNode, format: outputFormat)

        // Converter: input hardware format → 16kHz for sending.
        let inputFormat = input.outputFormat(forBus: 0)
        Log.note("CallAudio: input format = \(inputFormat)")
        converter = AVAudioConverter(from: inputFormat, to: targetFormat)

        // Player converter: 16kHz → output hardware format for playback.
        playerConverter = AVAudioConverter(from: targetFormat, to: outputFormat)

        input.installTap(onBus: 0, bufferSize: 1024, format: inputFormat) { [weak self] buffer, _ in
            self?.send(buffer: buffer)
        }

        do {
            try engine.start()
            player.play()
            Log.note("CallAudio: engine started, player playing")
        } catch {
            Log.err("CallAudio: engine start failed: \(error)")
        }
    }

    private func send(buffer: AVAudioPCMBuffer) {
        guard let data = encodePCM(buffer) else { return }
        guard !data.isEmpty else { return }
        var length = UInt32(data.count).bigEndian
        let frame = Data(bytes: &length, count: 4) + data
        connection?.send(content: frame, completion: .contentProcessed { error in
            if let error = error {
                Log.err("CallAudio: send error: \(error)")
            }
        })
    }

    private func play(data: Data) {
        let frameCount = AVAudioFrameCount(data.count / 2)
        guard frameCount > 0,
              let pcm = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: frameCount) else { return }
        pcm.frameLength = frameCount
        _ = data.withUnsafeBytes { src in
            memcpy(pcm.int16ChannelData![0], src.baseAddress!, data.count)
        }

        // Convert 16kHz → output hardware format before playing.
        guard let conv = playerConverter else {
            playerNode?.scheduleBuffer(pcm, completionHandler: nil)
            return
        }
        let outputFormat = conv.outputFormat
        let outFrameCapacity = AVAudioFrameCount(Double(frameCount) * outputFormat.sampleRate / targetFormat.sampleRate)
        guard let outBuffer = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: outFrameCapacity) else {
            playerNode?.scheduleBuffer(pcm, completionHandler: nil)
            return
        }
        var error: NSError?
        var consumed = false
        conv.convert(to: outBuffer, error: &error) { _, status in
            if consumed { status.pointee = .noDataNow; return nil }
            consumed = true
            status.pointee = .haveData
            return pcm
        }
        if let error = error {
            Log.dbg("CallAudio: player convert error: \(error)")
            return
        }
        playerNode?.scheduleBuffer(outBuffer, completionHandler: nil)
    }

    private func encodePCM(_ buffer: AVAudioPCMBuffer) -> Data? {
        if buffer.format == targetFormat {
            return pcmData(buffer: buffer)
        }
        guard let conv = converter else { return nil }
        let capacity = AVAudioFrameCount(targetFormat.sampleRate * 0.04)
        guard let output = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: capacity) else { return nil }
        var error: NSError?
        var consumed = false
        conv.convert(to: output, error: &error) { _, status in
            if consumed { status.pointee = .noDataNow; return nil }
            consumed = true
            status.pointee = .haveData
            return buffer
        }
        if let error = error {
            Log.dbg("CallAudio: convert error: \(error)")
            return nil
        }
        return pcmData(buffer: output)
    }

    private func pcmData(buffer: AVAudioPCMBuffer) -> Data? {
        guard let ch = buffer.int16ChannelData else { return nil }
        let bytes = Int(buffer.frameLength) * 2
        return Data(bytes: ch[0], count: bytes)
    }
}
