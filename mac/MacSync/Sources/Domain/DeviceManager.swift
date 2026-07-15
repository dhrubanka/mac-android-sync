import Foundation
import Network
import Combine
import CryptoKit

/// Persisted metadata about a paired peer.
struct Peer: Codable, Identifiable, Hashable {
    var id: String { deviceId }
    var deviceId: String
    var name: String
    var ed25519PubB64: String
    var features: [String]
    var lastSeen: Date?
    var trustedAt: Date
}

/// Tracks receiver-side monotonic lastSeenSeq per peer (for replay protection).
struct PeerSessionState: Codable {
    var lastSeenSeq: UInt64
    var pendingPIN: String?
    var pendingNonce: String?
    var pendingPeerEd25519: String?
}

@MainActor
final class DeviceManager: ObservableObject {
    static let shared = DeviceManager()

    @Published private(set) var pairedPeers: [Peer] = []
    @Published private(set) var liveChannels: [String: Any] = [:]      // deviceId -> SecureChannel (erased for @Published)
    @Published var transfers: [TransferRecord] = []
    @Published private(set) var pairingPIN: String?
    @Published private(set) var pairingFromDeviceId: String?
    @Published private(set) var status: String = "Idle"
    @Published private(set) var activeCall: ActiveCall?
    @Published private(set) var callAudioActive = false
    @Published private(set) var speakerOn = false
    @Published private(set) var contacts: [ContactEntry] = []

    // Pre-generated PIN so user can see it BEFORE Android connects.
    private var prePairingPIN: String?
    private var prePairingNonce: String?

    private var channels: [String: SecureChannel] = [:]
    private var peerStateStore: [String: PeerSessionState] = [:]       // in-memory; persisted later
    private var sendSeq: UInt64 = 0
    private let listener = WireListener(port: AppSettings.shared.port)
    private var discovery = Discovery()
    private var heartbeatTimers: [String: Timer] = [:]

    private let clipboard = ClipboardSync()
    private let fileTransfer = FileTransfer()
    private let urlHandoff = UrlHandoff()
    private let buffer = BufferStore()
    private let notifMirror = NotificationMirror()
    private let smsCalls = SmsCallsClient()
    private let callManager = CallManager()
    private let contactStore = ContactStore()

    var settings = AppSettings.shared

    private init() {
        DeviceIdentity.shared.ensure()
        loadPeers()
        callManager.onStateChange = { [weak self] call in self?.setActiveCall(call) }
        wireHandlers()
    }

    // MARK: - Lifecycle

    func bootstrap() {
        listener.onConnection = { [weak self] nw in
            guard let self = self else { return }
            Task { @MainActor in self.accept(nw) }
        }
        do { try listener.start() } catch { Log.err("listener: \(error)") }
        discovery.start()
        clipboard.start { [weak self] env in
            Task { @MainActor in self?.broadcastClipboard(env) }
        }
        status = "Listening on port \(settings.port)"
    }

    private func accept(_ nw: NWConnection) {
        let wire = WireConnection(nw, isServerSide: true)
        let ch = SecureChannel(wire)
        ch.onHandshakeComplete = { [weak self] peerId, pub in
            Task { await MainActor.run { self?.handleHandshake(peerId: peerId, pub: pub, channel: ch) } }
        }
        ch.onEnvelope = { [weak self] env in
            Task { await MainActor.run { self?.handle(env) } }
        }
        ch.onClose = { [weak self] err in
            Task { @MainActor in self?.channelClosed(ch, err: err) } }
        ch.start()
    }

    private func handleHandshake(peerId: String, pub: String, channel: SecureChannel) {
        if let idx = pairedPeers.firstIndex(where: { $0.deviceId == peerId }) {
            if pairedPeers[idx].ed25519PubB64 != pub {
                Log.err("pinned key mismatch for \(peerId) — dropping")
                channel.stop()
                return
            }
            pairedPeers[idx].lastSeen = Date()
            savePeers()
            channels[peerId] = channel
            liveChannels[peerId] = channel
            startHeartbeat(for: peerId)
            status = "Paired & secured with \(pairedPeers[idx].name)"
            return
        }
        // Unknown peer after secure handshake — initiate PIN challenge.
        channels[peerId] = channel
        liveChannels[peerId] = channel
        beginPairingChallenge(peerId: peerId, peerEd25519: pub)
    }

    /// Generates a 6-digit PIN, shows it in the menu bar, and sends a `PairingChallenge`
    /// envelope to the (just-handshaken) unknown peer so the Android UI can prompt the user.
    private func beginPairingChallenge(peerId: String, peerEd25519: String) {
        // Use pre-generated PIN if available (from the "Start Pairing" button), else generate now.
        let pin = prePairingPIN ?? String(format: "%06d", Int.random(in: 0..<1_000_000))
        let nonce = prePairingNonce ?? UUID().uuidString
        prePairingPIN = nil
        prePairingNonce = nil
        peerStateStore[peerId] = PeerSessionState(
            lastSeenSeq: peerStateStore[peerId]?.lastSeenSeq ?? 0,
            pendingPIN: pin,
            pendingNonce: nonce,
            pendingPeerEd25519: peerEd25519
        )
        pairingPIN = pin
        pairingFromDeviceId = peerId
        status = "Pairing request — enter this PIN on Android: \(pin)"
        Log.note("pairing PIN generated for \(peerId.prefix(8)): \(pin)")

        var p = Envelope.Payload()
        p.deviceId = DeviceIdentity.shared.deviceId
        p.pubKeyB64 = DeviceIdentity.shared.publicKeyB64
        p.nonce = nonce
        sendTo(peerId, env: .make(.pairingChallenge, deviceId: DeviceIdentity.shared.deviceId, payload: p))
    }

    private func channelClosed(_ ch: SecureChannel, err: Error?) {
        if let err = err { Log.dbg("channel closed: \(err)") }
        let peerId = channels.first { $0.value === ch }?.key
        channels = channels.filter { $0.value !== ch }
        liveChannels = channels.reduce(into: [:]) { $0[$1.key] = $1.value }
        if let peerId = peerId {
            heartbeatTimers[peerId]?.invalidate()
            heartbeatTimers.removeValue(forKey: peerId)
            if pairedPeers.contains(where: { $0.deviceId == peerId }) {
                status = "Disconnected from \(peerId.prefix(8))"
            } else if pairingFromDeviceId == peerId {
                status = "Pairing cancelled"
                pairingPIN = nil
                pairingFromDeviceId = nil
            }
        }
    }

    private func startHeartbeat(for peerId: String) {
        heartbeatTimers[peerId]?.invalidate()
        let timer = Timer.scheduledTimer(withTimeInterval: 15.0, repeats: true) { [weak self] _ in
            Task { @MainActor in
                guard let self = self, self.channels[peerId] != nil else { return }
                var p = Envelope.Payload(); p.ts = ISO8601DateFormatter().string(from: Date())
                self.sendTo(peerId, env: .make(.ping, deviceId: DeviceIdentity.shared.deviceId, payload: p))
            }
        }
        heartbeatTimers[peerId] = timer
    }

    // MARK: - Send

    nonisolated func send(_ env: Envelope) {
        Task { @MainActor in
            self.sendSeq += 1
            var e = env
            e.seq = self.sendSeq
            e.deviceId = DeviceIdentity.shared.deviceId
            for (_, ch) in self.channels { ch.send(e) }
        }
    }

    func sendTo(_ peerId: String, env: Envelope) {
        sendSeq += 1
        var e = env
        e.deviceId = DeviceIdentity.shared.deviceId
        e.seq = sendSeq
        channels[peerId]?.send(e)
    }

    private func broadcastClipboard(_ env: Envelope) {
        guard !pairedPeers.isEmpty else { return }
        send(env)
    }

    // MARK: - Receive / route

    private func wireHandlers() {
        clipboard.onLocalChange = { [weak self] env in
            Task { @MainActor in self?.broadcastClipboard(env) }
        }
    }

private func handle(_ env: Envelope) {
        guard env.v == 1 else { Log.err("unsupported v \(env.v)"); return }
        Log.note("recv: \(env.type.rawValue) seq=\(env.seq) from \(env.deviceId.prefix(8))")
        if let st = peerStateStore[env.deviceId], env.seq <= st.lastSeenSeq, env.type != .ping {
            Log.dbg("drop replay seq=\(env.seq) from \(env.deviceId.prefix(8))"); return
        }
        peerStateStore[env.deviceId, default: PeerSessionState(lastSeenSeq: 0)].lastSeenSeq = env.seq

        // Drop non-pairing messages from unpaired peers
        let isPaired = pairedPeers.contains { $0.deviceId == env.deviceId }
        let isPairingMessage = env.type == .pairingConfirm || env.type == .unpair || env.type == .ping || env.type == .pong
        if !isPaired && !isPairingMessage {
            Log.dbg("drop \(env.type.rawValue) from unpaired \(env.deviceId.prefix(8))")
            return
        }

        switch env.type {
        case .ping: replyPong(env)
        case .pong: break
        case .pairingConfirm:  handlePairingConfirm(env)
        case .unpair:          handleUnpair(env)
        case .clipboardSync:   clipboard.receive(env, from: env.deviceId)
        case .urlOpen:         urlHandoff.open(env)
        case .bufferAppend:    buffer.append(env)
        case .fileOffer:       fileTransfer.receiveOffer(env, from: env.deviceId) { [weak self] resp, dest in self?.sendTo(dest ?? env.deviceId, env: resp) }
        case .fileAccept:      fileTransfer.receiveAccept(env)
        case .fileChunk:       fileTransfer.receiveChunk(env)
        case .fileAck:         fileTransfer.receiveAck(env)
        case .fileDone:        fileTransfer.receiveDone(env)
        case .notificationMirror: notifMirror.present(env)
        case .callEvent: callManager.receive(env, peerId: env.deviceId)
        case .contactListResult: contactStore.receive(env)
        case .notificationAction, .smsList, .smsListResult, .smsReply,
             .callAction, .contactList, .error, .pairingHello, .pairingChallenge, .pairingDone:
            Log.dbg("unhandled \(env.type.rawValue) on Mac side")
        }
    }

    private func replyPong(_ env: Envelope) {
        var p = Envelope.Payload()
        p.ts = ISO8601DateFormatter().string(from: Date())
        sendTo(env.deviceId, env: .make(.pong, deviceId: DeviceIdentity.shared.deviceId, payload: p))
    }

    // MARK: - Pairing dance (PIN challenge/response)

    private func handlePairingConfirm(_ env: Envelope) {
        Log.note("handlePairingConfirm from \(env.deviceId.prefix(8))")
        guard var st = peerStateStore[env.deviceId] else {
            Log.err("pairing confirm: no peer state for \(env.deviceId.prefix(8))"); return
        }
        guard let pin = st.pendingPIN else { Log.err("pairing confirm: no pending PIN"); return }
        guard let nonce = st.pendingNonce else { Log.err("pairing confirm: no pending nonce"); return }
        guard let peerEd = st.pendingPeerEd25519 else { Log.err("pairing confirm: no pending peer ed25519"); return }
        guard let sigB64 = env.payload.sigB64, let sig = Data(base64Encoded: sigB64) else {
            Log.err("pairing confirm: missing or bad sigB64"); return
        }
        let signed = (DeviceIdentity.shared.deviceId.data(using: .utf8) ?? Data()) + (nonce.data(using: .utf8) ?? Data()) + (pin.data(using: .utf8) ?? Data())
        Log.note("verifying signature: pin=\(pin) nonce=\(nonce.prefix(12)) dataLen=\(signed.count)")
        guard DeviceIdentity.shared.verify(sig, of: signed, publicKeyB64: peerEd) else {
            Log.err("pairing confirm: signature mismatch on PIN")
            var p = Envelope.Payload(); p.ok = false; p.reason = "bad signature"
            sendTo(env.deviceId, env: .make(.pairingDone, deviceId: DeviceIdentity.shared.deviceId, payload: p))
            return
        }
        Log.note("signature verified ✓ — peer accepted")
        let peer = Peer(deviceId: env.deviceId,
                        name: "Android-\(String(env.deviceId.suffix(6)))",
                        ed25519PubB64: peerEd,
                        features: env.payload.features ?? [],
                        lastSeen: Date(),
                        trustedAt: Date())
        pairedPeers.append(peer)
        savePeers()
        st.pendingPIN = nil; st.pendingNonce = nil; st.pendingPeerEd25519 = nil
        peerStateStore[env.deviceId] = st
        pairingPIN = nil; pairingFromDeviceId = nil
        startHeartbeat(for: env.deviceId)
        status = "Paired with \(peer.name) ✓"

        var p = Envelope.Payload()
        p.ok = true
        p.features = peer.features
        sendTo(env.deviceId, env: .make(.pairingDone, deviceId: DeviceIdentity.shared.deviceId, payload: p))
        Log.note("PairingDone sent to \(peer.name)")
    }

    private func handleUnpair(_ env: Envelope) {
        pairedPeers.removeAll { $0.deviceId == env.deviceId }
        heartbeatTimers[env.deviceId]?.invalidate()
        heartbeatTimers.removeValue(forKey: env.deviceId)
        channels[env.deviceId]?.stop()
        channels[env.deviceId] = nil
        liveChannels.removeValue(forKey: env.deviceId)
        KeychainStore.shared.unpin(deviceId: env.deviceId)
        savePeers()
        status = "Unpaired \(env.deviceId.prefix(8))"
    }

    func unpair(_ peer: Peer) {
        // Send Unpair envelope to the Android so it clears its pairing state too
        sendTo(peer.deviceId, env: .make(.unpair, deviceId: DeviceIdentity.shared.deviceId))
        // Remove locally
        pairedPeers.removeAll { $0.deviceId == peer.deviceId }
        heartbeatTimers[peer.deviceId]?.invalidate()
        heartbeatTimers.removeValue(forKey: peer.deviceId)
        channels[peer.deviceId]?.stop()
        channels[peer.deviceId] = nil
        liveChannels.removeValue(forKey: peer.deviceId)
        KeychainStore.shared.unpin(deviceId: peer.deviceId)
        savePeers()
        status = "Unpaired \(peer.name)"
    }

    // MARK: - Persistence

    private func loadPeers() {
        guard let data = UserDefaults.standard.data(forKey: "pairedPeers"),
              let peers = try? Wire.decoder.decode([Peer].self, from: data) else { return }
        pairedPeers = peers
    }
    private func savePeers() {
        if let data = try? Wire.encoder.encode(pairedPeers) {
            UserDefaults.standard.set(data, forKey: "pairedPeers")
        }
    }

    func sendClipboardNow() { clipboard.broadcastNow() }
    func setContacts(_ entries: [ContactEntry]) { contacts = entries }
    func setActiveCall(_ call: ActiveCall?) {
        activeCall = call
        if call == nil {
            callAudioActive = false
            speakerOn = false
        }
    }

    // MARK: - Pre-generated pairing PIN

    /// Called from the menu bar "Start Pairing" button. Generates a PIN + nonce
    /// immediately so the user can see it and type it on Android while the
    /// connection comes up. When Android connects and the secure handshake completes,
    /// `beginPairingChallenge` will consume these pre-generated values.
    func startPairing() {
        prePairingPIN = String(format: "%06d", Int.random(in: 0..<1_000_000))
        prePairingNonce = UUID().uuidString
        pairingPIN = prePairingPIN
        status = "Pairing PIN ready — enter \(prePairingPIN!) on your Android device"
        Log.note("pre-generated pairing PIN: \(prePairingPIN!)")
    }
    func sendFile(_ url: URL, to peerId: String?) {
        fileTransfer.send(url: url, to: peerId) { [weak self] env, dest in
            Task { @MainActor in if let d = dest { self?.sendTo(d, env: env) } else { self?.send(env) } }
        }
    }

    func sendURL(_ s: String) {
        var p = Envelope.Payload(); p.url = s; p.ts = ISO8601DateFormatter().string(from: Date())
        send(.make(.urlOpen, deviceId: DeviceIdentity.shared.deviceId, payload: p))
    }

    // MARK: - Calls

    private let callAudioPort: UInt16 = 47192

    func answerActiveCall() {
        guard let c = activeCall else { return }
        callManager.answer(callId: c.id, peerId: c.peerId)
    }
    func declineActiveCall() {
        guard let c = activeCall else { return }
        callManager.decline(callId: c.id, peerId: c.peerId)
    }
    func endActiveCall() {
        guard let c = activeCall else { return }
        callManager.end(callId: c.id, peerId: c.peerId)
    }
    func toggleCallMute() {
        guard let c = activeCall else { return }
        callManager.toggleCallMute(callId: c.id, peerId: c.peerId, muted: c.muted)
    }
    func toggleSpeaker() {
        guard let c = activeCall else { return }
        callManager.toggleSpeaker(callId: c.id, peerId: c.peerId, on: !speakerOn)
        speakerOn.toggle()
    }
    func dial(number: String) {
        guard let peerId = pairedPeers.first?.deviceId else { return }
        callManager.dial(number: number, peerId: peerId)
        // Optimistically show dialing UI; Android will confirm with CallEvent.
        activeCall = ActiveCall(id: UUID().uuidString, peerId: peerId,
                                number: number, contactName: nil,
                                state: .dialing, muted: false)
    }
    func requestContacts(query: String = "") {
        guard let peerId = pairedPeers.first?.deviceId else { return }
        contactStore.request(query: query, peerId: peerId)
    }
    func toggleCallAudioHandoff() {
        guard let c = activeCall else { return }
        if callAudioActive {
            callManager.stopAudioHandoff(callId: c.id, peerId: c.peerId)
            CallAudio.shared.stop()
            callAudioActive = false
        } else {
            callManager.requestAudioHandoff(callId: c.id, peerId: c.peerId, audioPort: Int(callAudioPort))
            CallAudio.shared.start(port: callAudioPort)
            callAudioActive = true
        }
    }
}