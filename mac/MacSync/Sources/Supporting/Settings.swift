import Foundation

/// User-facing/persisted settings backed by UserDefaults.
final class AppSettings: ObservableObject {
    static let shared = AppSettings()

    private let d = UserDefaults.standard

    @Published var port: UInt16 {
        didSet { d.set(Int(port), forKey: "port") }
    }
    @Published var autoAcceptFiles: Bool {
        didSet { d.set(autoAcceptFiles, forKey: "autoAcceptFiles") }
    }
    @Published var autoAcceptImages: Bool {
        didSet { d.set(autoAcceptImages, forKey: "autoAcceptImages") }
    }
    @Published var downloadFolder: String {
        didSet { d.set(downloadFolder, forKey: "downloadFolder") }
    }
    @Published var bufferEnabled: Bool {
        didSet { d.set(bufferEnabled, forKey: "bufferEnabled") }
    }

    private init() {
        port = UInt16(d.object(forKey: "port") as? Int ?? 47191)
        autoAcceptFiles = d.object(forKey: "autoAcceptFiles") as? Bool ?? true
        autoAcceptImages = d.object(forKey: "autoAcceptImages") as? Bool ?? true
        downloadFolder = d.string(forKey: "downloadFolder") ?? (FileManager.default.urls(for: .downloadsDirectory, in: .userDomainMask).first?.path ?? "~/Downloads")
        bufferEnabled = d.object(forKey: "bufferEnabled") as? Bool ?? true
    }
}