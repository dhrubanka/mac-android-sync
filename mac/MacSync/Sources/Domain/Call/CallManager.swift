import Foundation

/// Lifecycle state of a phone call forwarded from the Android device.
enum CallState: String, Equatable {
    case incoming, dialing, ringing, connected, held, disconnected
}

/// A call currently surfaced in the Mac menu bar.
struct ActiveCall: Identifiable, Equatable {
    let id: String
    let peerId: String
    let number: String
    let contactName: String?
    var state: CallState
    var muted: Bool
}

/// Processes [CallEvent] envelopes from Android and sends [CallAction] commands back.
@MainActor
final class CallManager {
    var onStateChange: ((ActiveCall?) -> Void)?

    private func update(_ call: ActiveCall?) {
        onStateChange?(call)
    }

    func receive(_ env: Envelope, peerId: String) {
        guard let callId = env.payload.callId, let raw = env.payload.kind else {
            Log.dbg("CallEvent missing callId or kind")
            return
        }
        let state = CallState(rawValue: raw) ?? .incoming
        let number = env.payload.number ?? ""
        let muted = env.payload.muted ?? false

        if state == .disconnected {
            update(nil)
            // Add a brief call-log entry so the user sees the completed call.
            DeviceManager.shared.transfers.append(
                TransferRecord(id: callId, kind: .call,
                               name: env.payload.contactName ?? number,
                               bytesTotal: 0, bytesDone: 0,
                               state: .done, ts: Date(),
                               peerName: "Phone")
            )
            return
        }

        let call = ActiveCall(
            id: callId,
            peerId: peerId,
            number: number,
            contactName: env.payload.contactName,
            state: state,
            muted: muted
        )
        update(call)
    }

    func answer(callId: String, peerId: String) {
        sendAction(peerId: peerId, callId: callId, action: "answer")
    }
    func decline(callId: String, peerId: String) {
        sendAction(peerId: peerId, callId: callId, action: "decline")
    }
    func end(callId: String, peerId: String) {
        sendAction(peerId: peerId, callId: callId, action: "end")
    }
    func toggleCallMute(callId: String, peerId: String, muted: Bool) {
        sendAction(peerId: peerId, callId: callId, action: muted ? "unmute" : "mute")
    }
    func toggleSpeaker(callId: String, peerId: String, on: Bool) {
        sendAction(peerId: peerId, callId: callId, action: on ? "speaker_on" : "speaker_off")
    }
    func dial(number: String, peerId: String) {
        let callId = UUID().uuidString
        var p = Envelope.Payload(); p.callId = callId; p.action = "dial"; p.number = number
        sendTo(peerId: peerId, payload: p)
    }

    func requestAudioHandoff(callId: String, peerId: String, audioPort: Int) {
        var p = Envelope.Payload()
        p.callId = callId
        p.action = "hiq"
        p.audioPort = audioPort
        sendTo(peerId: peerId, payload: p)
    }

    func stopAudioHandoff(callId: String, peerId: String) {
        var p = Envelope.Payload(); p.callId = callId; p.action = "bye"
        sendTo(peerId: peerId, payload: p)
    }

    private func sendAction(peerId: String, callId: String, action: String) {
        var p = Envelope.Payload(); p.callId = callId; p.action = action
        sendTo(peerId: peerId, payload: p)
    }

    private func sendTo(peerId: String, payload: Envelope.Payload) {
        Task { @MainActor in
            DeviceManager.shared.sendTo(peerId, env: .make(.callAction, deviceId: DeviceIdentity.shared.deviceId, payload: payload))
        }
    }
}
