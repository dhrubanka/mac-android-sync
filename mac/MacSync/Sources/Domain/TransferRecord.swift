import Foundation

struct TransferRecord: Identifiable, Hashable {
    enum Kind: String, Hashable { case clipboard, fileIn, fileOut, url, notif, call }
    enum State: String, Hashable { case pending, inProgress, done, failed, declined }
    let id: String
    let kind: Kind
    let name: String
    var bytesTotal: Int64
    var bytesDone: Int64
    var state: State
    let ts: Date
    var peerName: String?
    var error: String?
    var localPath: String?
}