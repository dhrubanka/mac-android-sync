import Foundation
import UserNotifications

/// Receives NotificationMirror envelopes from Android and presents them via macOS
/// UserNotifications framework. Reply/decline actions are bounced back as
/// NotificationAction envelopes (handled by a UNUserNotificationCenterDelegate).
final class NotificationMirror: NSObject, UNUserNotificationCenterDelegate {
    override init() {
        super.init()
        UNUserNotificationCenter.current().delegate = self
        Task { try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
    }

    func present(_ env: Envelope) {
        guard let id = env.payload.notifId else { return }
        let content = UNMutableNotificationContent()
        content.title = env.payload.title ?? env.payload.app ?? "Android"
        content.body = env.payload.text ?? env.payload.title ?? ""
        if env.payload.replySupported == true {
            let reply = UNTextInputNotificationAction(identifier: "REPLY",
                                                      title: "Reply", options: [],
                                                      textInputButtonTitle: "Send",
                                                      textInputPlaceholder: "Reply…")
            let cat = UNNotificationCategory(identifier: "MASYNC_NOTIF", actions: [reply], intentIdentifiers: [], options: [])
            UNUserNotificationCenter.current().setNotificationCategories([cat])
            content.categoryIdentifier = "MASYNC_NOTIF"
            content.userInfo = ["notifId": id, "peer": env.deviceId]
        }
        let req = UNNotificationRequest(identifier: id, content: content, trigger: nil)
        Task { try? await UNUserNotificationCenter.current().add(req) }
        Task { @MainActor in
            DeviceManager.shared.transfers.insert(.init(id: UUID().uuidString, kind: .notif, name: content.title,
                                                        bytesTotal: 0, bytesDone: 0, state: .done, ts: Date(),
                                                        peerName: env.deviceId), at: 0)
        }
    }

    func userNotificationCenter(_ c: UNUserNotificationCenter,
                                didReceive res: UNNotificationResponse) async {
        guard let notifId = res.notification.request.content.userInfo["notifId"] as? String,
              let peerId = res.notification.request.content.userInfo["peer"] as? String else { return }
        var p = Envelope.Payload()
        p.notifId = notifId
        if let t = res as? UNTextInputNotificationResponse {
            p.action = "reply"
            p.replyText = t.userText
        } else {
            p.action = "dismiss"
        }
        Task { @MainActor in DeviceManager.shared.sendTo(peerId, env: .make(.notificationAction, deviceId: DeviceIdentity.shared.deviceId, payload: p)) }
    }
}