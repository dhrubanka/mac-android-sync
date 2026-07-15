import Foundation

/// Stores the cached contacts list from the paired Android device and
/// sends [ContactList] requests.
@MainActor
final class ContactStore {

    func receive(_ env: Envelope) {
        DeviceManager.shared.setContacts(env.payload.contacts ?? [])
    }

    func request(query: String = "", peerId: String) {
        var p = Envelope.Payload()
        p.query = query
        DeviceManager.shared.sendTo(peerId, env: .make(.contactList, deviceId: DeviceIdentity.shared.deviceId, payload: p))
    }
}
