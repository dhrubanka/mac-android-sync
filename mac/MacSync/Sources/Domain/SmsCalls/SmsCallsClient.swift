import Foundation

/// Mac-side SMS/calls client. v1 scaffold:
/// - SMS list requests are sent to the paired Android (handled by `NotificationListenerService` remote input).
/// - Call decline is sent as `CallAction`.
/// Full UI (inbox popover, reply sheet) is a later phase. This file exists to register
/// the route code path so the device manager compiles without per-type plumbing.
final class SmsCallsClient {
    func requestSmsList(_ peerId: String) {
        let env = Envelope.make(.smsList, deviceId: DeviceIdentity.shared.deviceId)
        Task { @MainActor in DeviceManager.shared.sendTo(peerId, env: env) }
    }
    func declineCall(_ callId: String, peerId: String) {
        var p = Envelope.Payload(); p.callId = callId; p.action = "decline"
        Task { @MainActor in DeviceManager.shared.sendTo(peerId, env: .make(.callAction, deviceId: DeviceIdentity.shared.deviceId, payload: p)) }
    }
}