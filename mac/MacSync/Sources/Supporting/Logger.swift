import Foundation
import os

enum Log {
    static let logger = Logger(subsystem: "com.masync.MacSync", category: "app")
    static func note(_ msg: String) { logger.notice("\(msg, privacy: .public)") }
    static func err(_ msg: String)  { logger.error("\(msg, privacy: .public)") }
    static func dbg(_ msg: String)  { logger.debug("\(msg, privacy: .public)") }
}