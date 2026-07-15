import SwiftUI
import AppKit
import QuickLook
import QuickLookThumbnailing

struct MenuView: View {
    @EnvironmentObject var dm: DeviceManager
    @State private var copiedIP = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            header
            Divider()
            networkCard
            Divider()
            if dm.pairingPIN != nil {
                pairingCard
                Divider()
            }
            if dm.pairedPeers.isEmpty && dm.pairingPIN == nil {
                startPairingCard
                Divider()
            }
            if !dm.pairedPeers.isEmpty {
                peersCard
                Divider()
            }
            actionsRow
            Divider()
            if !dm.transfers.isEmpty {
                activityCard
                Divider()
            }
            footer
        }
        .frame(width: 380, height: 420)
        .background(.regularMaterial)
    }

    // MARK: Header

    private var header: some View {
        HStack {
            Image(systemName: "arrow.triangle.2.circlepath.circle.fill")
                .font(.title2).foregroundStyle(.tint)
            Text("MacSync").font(.headline)
            Spacer()
            Text("v0.1").font(.caption2).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
    }

    // MARK: Network card — shows IP + port

    private var networkCard: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Image(systemName: "wifi").foregroundStyle(.secondary).font(.caption)
                Text("Network").font(.caption).foregroundStyle(.secondary)
                Spacer()
            }
            HStack {
                Text(LocalIP.primary).font(.system(.body, design: .monospaced)).bold()
                Spacer()
                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(LocalIP.primary, forType: .string)
                    copiedIP = true
                    DispatchQueue.main.asyncAfter(deadline: .now() + 2) { copiedIP = false }
                } label: {
                    Image(systemName: copiedIP ? "checkmark" : "doc.on.doc")
                }
                .buttonStyle(.borderless)
                .help("Copy IP address")
            }
            Text("Port \(dm.settings.port)").font(.caption2).foregroundStyle(.secondary)
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
    }

    // MARK: Start pairing card

    private var startPairingCard: some View {
        HStack {
            Image(systemName: "key.fill").foregroundStyle(.orange)
            Text("No paired device").font(.callout).foregroundStyle(.secondary)
            Spacer()
            Button {
                dm.startPairing()
            } label: {
                Label("Generate PIN", systemImage: "key")
            }
            .buttonStyle(.borderedProminent).controlSize(.small)
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
    }

    // MARK: Pairing card — shows when PIN is active

    private var pairingCard: some View {
        HStack {
            Image(systemName: "number.square.fill").foregroundStyle(.orange).font(.title2)
            VStack(alignment: .leading) {
                Text("Pairing PIN").font(.caption).foregroundStyle(.secondary)
                Text(dm.pairingPIN ?? "------")
                    .font(.system(.title, design: .monospaced)).bold()
                    .textSelection(.enabled)
            }
            Spacer()
            Image(systemName: "ipad.and.iphone.foreground")
                .foregroundStyle(.tertiary).font(.title2)
        }
        .padding(.horizontal, 16).padding(.vertical, 12)
    }

    // MARK: Peers card

    private var peersCard: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Paired Devices").font(.caption).foregroundStyle(.secondary)
            ForEach(dm.pairedPeers) { p in
                HStack {
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(.green).font(.caption)
                    Text(p.name).font(.callout)
                    Spacer()
                    Button("Unpair") { dm.unpair(p) }
                        .buttonStyle(.borderless).controlSize(.small)
                }
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
    }

    // MARK: Actions

    private var actionsRow: some View {
        HStack(spacing: 8) {
            ActionBtn("Sync Clipboard", "doc.on.clipboard") { dm.sendClipboardNow() }
            ActionBtn("Send File…", "paperplane") { pickFile() }
            ActionBtn("Send URL", "link") { pasteURL() }
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
    }

    private func ActionBtn(_ label: String, _ icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            VStack {
                Image(systemName: icon).font(.body)
                Text(label).font(.caption2)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
    }

    // MARK: Activity

    private var activityCard: some View {
        ScrollView { VStack(alignment: .leading, spacing: 2) {
            ForEach(dm.transfers.prefix(30)) { t in
                TransferRowView(t: t)
            }
        } }
        .frame(maxHeight: 140)
    }

    // MARK: Footer

    private var footer: some View {
        HStack {
            Circle().fill(stateColor).frame(width: 8, height: 8)
            Text(dm.status).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            Spacer()
            Button("Quit") { NSApp.terminate(nil) }
                .buttonStyle(.borderless).controlSize(.small)
        }
        .padding(.horizontal, 16).padding(.vertical, 8)
    }

    // MARK: Helpers

    private var stateColor: Color {
        if dm.pairingPIN != nil { return .orange }
        if !dm.pairedPeers.isEmpty { return .green }
        return .gray
    }
    private func transferTint(_ t: TransferRecord) -> Color {
        switch t.state { case .done: return .green; case .failed: return .red; case .declined: return .orange; default: return .blue }
    }
    private func progressLabel(_ t: TransferRecord) -> String {
        if t.bytesTotal > 0 {
            return String(format: "%.0f%% · %@", Double(t.bytesDone) / Double(max(t.bytesTotal, 1)) * 100,
                          ByteCountFormatter.string(fromByteCount: t.bytesTotal, countStyle: .file))
        }
        return t.ts.formatted(date: .omitted, time: .shortened)
    }
    private func pickFile() {
        let panel = NSOpenPanel()
        if panel.runModal() == .OK, let url = panel.url {
            dm.sendFile(url, to: dm.pairedPeers.first?.deviceId)
        }
    }
    private func pasteURL() {
        if let s = NSPasteboard.general.string(forType: .string),
           let u = URL(string: s), u.scheme?.hasPrefix("http") == true {
            dm.sendURL(s)
        }
    }
}

// MARK: Transfer row with icon + open action

struct TransferRowView: View {
    let t: TransferRecord
    @State private var thumb: NSImage? = nil

    var body: some View {
        HStack(spacing: 6) {
            if let img = thumb {
                Image(nsImage: img)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 18, height: 18)
                    .cornerRadius(3)
            } else {
                Image(systemName: transferIcon(t))
                    .foregroundStyle(transferTint(t))
                    .font(.caption)
                    .frame(width: 18, height: 18)
            }
            VStack(alignment: .leading) {
                Text(t.name).font(.caption).lineLimit(1)
                Text(progressLabel(t)).font(.system(.caption2, design: .monospaced))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            Text(t.state.rawValue.capitalized).font(.caption2).foregroundStyle(.secondary)
            if canOpen {
                Button {
                    openFile()
                } label: {
                    Image(systemName: "arrow.up.forward.app").font(.caption2)
                }
                .buttonStyle(.borderless)
                .controlSize(.small)
                .help("Open file")
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 2)
        .onAppear { generateThumbnail() }
    }

    private var canOpen: Bool {
        t.state == .done && t.localPath != nil
    }

    private func openFile() {
        guard let path = t.localPath else { return }
        let url = URL(fileURLWithPath: path)
        NSWorkspace.shared.open(url)
    }

    private func generateThumbnail() {
        guard let path = t.localPath else { return }
        let url = URL(fileURLWithPath: path)
        let size = CGSize(width: 36, height: 36)
        let scale = NSScreen.main?.backingScaleFactor ?? 2.0
        let request = QLThumbnailGenerator.Request(fileAt: url, size: size, scale: scale, representationTypes: .thumbnail)
        QLThumbnailGenerator.shared.generateBestRepresentation(for: request) { rep, error in
            if let rep = rep {
                self.thumb = rep.nsImage
            }
        }
    }

    private func transferIcon(_ t: TransferRecord) -> String {
        switch t.kind {
        case .clipboard: return "doc.on.clipboard"
        case .fileIn: return "arrow.down.doc"
        case .fileOut: return "arrow.up.doc"
        case .url: return "link"
        case .notif: return "bell.badge"
        }
    }

    private func transferTint(_ t: TransferRecord) -> Color {
        switch t.state { case .done: return .green; case .failed: return .red; case .declined: return .orange; default: return .blue }
    }

    private func progressLabel(_ t: TransferRecord) -> String {
        if t.bytesTotal > 0 {
            return String(format: "%.0f%% · %@", Double(t.bytesDone) / Double(max(t.bytesTotal, 1)) * 100,
                          ByteCountFormatter.string(fromByteCount: t.bytesTotal, countStyle: .file))
        }
        return t.ts.formatted(date: .omitted, time: .shortened)
    }
}