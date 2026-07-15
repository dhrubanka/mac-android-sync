import SwiftUI
import AppKit
import QuickLook
import QuickLookThumbnailing

struct MenuView: View {
    @EnvironmentObject var dm: DeviceManager
    @State private var copiedIP = false
    @State private var showPhonePanel = false
    @State private var contactQuery = ""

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
            if dm.activeCall != nil {
                callCard
                Divider()
            } else if showPhonePanel {
                phonePanel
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
        .frame(width: 400)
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

    // MARK: Active call card

    private var callCard: some View {
        HStack(spacing: 12) {
            ZStack {
                Circle().fill(callCardColor.opacity(0.12)).frame(width: 44, height: 44)
                Image(systemName: callIcon).font(.title3).foregroundStyle(callCardColor)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(dm.activeCall?.contactName ?? dm.activeCall?.number ?? "Unknown")
                    .font(.callout).lineLimit(1)
                if (dm.activeCall?.contactName) != nil {
                    Text(dm.activeCall?.number ?? "").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Text(dm.activeCall?.state.rawValue.capitalized ?? "")
                    .font(.caption2).foregroundStyle(.secondary)
            }
            Spacer()
            HStack(spacing: 8) {
                if dm.activeCall?.state == .incoming || dm.activeCall?.state == .ringing {
                    Button { dm.answerActiveCall() } label: {
                        Image(systemName: "phone.fill").foregroundStyle(.white)
                            .padding(8).background(Circle().fill(.green))
                    }.buttonStyle(.plain)
                }
                if dm.activeCall?.state == .connected || dm.activeCall?.state == .held {
                    Button { dm.toggleCallMute() } label: {
                        Image(systemName: dm.activeCall?.muted == true ? "mic.slash.fill" : "mic.fill")
                            .foregroundStyle(.white)
                            .padding(8).background(Circle().fill(.orange))
                    }.buttonStyle(.plain)
                    Button { dm.toggleSpeaker() } label: {
                        Image(systemName: dm.speakerOn ? "speaker.wave.3.fill" : "speaker.fill")
                            .foregroundStyle(.white)
                            .padding(8).background(Circle().fill(dm.speakerOn ? .blue : .gray))
                    }.buttonStyle(.plain)
                    Button { dm.toggleCallAudioHandoff() } label: {
                        Image(systemName: dm.callAudioActive ? "headphones" : "iphone")
                            .foregroundStyle(.white)
                            .padding(8).background(Circle().fill(dm.callAudioActive ? .blue : .gray))
                    }.buttonStyle(.plain)
                }
                Button { dm.activeCall?.state == .connected ? dm.endActiveCall() : dm.declineActiveCall() } label: {
                    Image(systemName: "phone.down.fill").foregroundStyle(.white)
                        .padding(8).background(Circle().fill(.red))
                }.buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
    }

    private var callCardColor: Color {
        switch dm.activeCall?.state {
        case .connected, .held: return .green
        case .incoming, .ringing: return .orange
        default: return .blue
        }
    }
    private var callIcon: String {
        switch dm.activeCall?.state {
        case .connected, .held: return "phone.fill"
        case .incoming, .ringing: return "phone.badge.waveform.fill"
        default: return "phone.arrow.up.right.fill"
        }
    }

    // MARK: Phone dial panel

    private var phonePanel: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("Search contacts", text: $contactQuery)
                    .textFieldStyle(.plain)
                    .onChange(of: contactQuery) { q in
                        dm.requestContacts(query: q)
                    }
            }
            .padding(6)
            .background(.secondary.opacity(0.08))
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))

            if dm.contacts.isEmpty {
                Text("Type a number or search contacts…")
                    .font(.caption).foregroundStyle(.secondary)
            } else {
                ScrollView(showsIndicators: true) {
                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(dm.contacts) { c in
                            Button {
                                dm.dial(number: c.number)
                                showPhonePanel = false
                            } label: {
                                HStack {
                                    VStack(alignment: .leading, spacing: 1) {
                                        Text(c.name).font(.callout).foregroundStyle(.primary)
                                        Text(c.number).font(.caption).foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    Image(systemName: "phone.fill.arrow.up.right").font(.caption).foregroundStyle(.tint)
                                }
                                .padding(.vertical, 5)
                            }
                            .buttonStyle(.borderless)
                            Divider()
                        }
                    }
                }
                .frame(maxHeight: 160)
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
            ActionBtn(showPhonePanel ? "Hide Phone" : "Phone", "phone.fill") {
                withAnimation(.easeInOut(duration: 0.15)) {
                    showPhonePanel.toggle()
                    if showPhonePanel { dm.requestContacts(query: contactQuery) }
                }
            }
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
        .frame(maxHeight: 220)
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
        HStack(spacing: 10) {
            // Icon or thumbnail
            fileIcon
                .frame(width: 32, height: 32)

            // Info
            VStack(alignment: .leading, spacing: 2) {
                Text(t.name)
                    .font(.system(size: 12, weight: .medium))
                    .lineLimit(1)
                Text(metaLine)
                    .font(.system(size: 10, design: .monospaced))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                if t.bytesTotal > 0 && t.state != .done && t.state != .failed {
                    ProgressView(value: Double(t.bytesDone), total: Double(max(t.bytesTotal, 1)))
                        .controlSize(.mini)
                        .frame(height: 4)
                }
            }
            .frame(minHeight: 32)

            Spacer(minLength: 4)

            // Status chip
            StatusPill(state: t.state)

            // Open button for completed files
            if canOpen {
                Button {
                    openFile()
                } label: {
                    Image(systemName: "arrow.up.forward.app")
                        .font(.system(size: 10))
                }
                .buttonStyle(.borderless)
                .controlSize(.mini)
                .help("Open file")
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 5)
        .contentShape(Rectangle())
        .onTapGesture {
            if canOpen { openFile() }
        }
        .onAppear { generateThumbnail() }
    }

    @ViewBuilder
    private var fileIcon: some View {
        if let img = thumb {
            Image(nsImage: img)
                .resizable()
                .scaledToFill()
                .frame(width: 28, height: 28)
                .clipShape(RoundedRectangle(cornerRadius: 6, style: .continuous))
        } else {
            ZStack {
                RoundedRectangle(cornerRadius: 7, style: .continuous)
                    .fill(iconColor.opacity(0.12))
                    .frame(width: 28, height: 28)
                Image(systemName: iconName)
                    .font(.system(size: 13))
                    .foregroundStyle(iconColor)
            }
        }
    }

    private var canOpen: Bool {
        t.state == .done && t.localPath != nil
    }

    private func openFile() {
        guard let path = t.localPath else { return }
        NSWorkspace.shared.open(URL(fileURLWithPath: path))
    }

    private func generateThumbnail() {
        guard let path = t.localPath else { return }
        let url = URL(fileURLWithPath: path)
        let size = CGSize(width: 56, height: 56)
        let scale = NSScreen.main?.backingScaleFactor ?? 2.0
        let request = QLThumbnailGenerator.Request(fileAt: url, size: size, scale: scale, representationTypes: .thumbnail)
        QLThumbnailGenerator.shared.generateBestRepresentation(for: request) { rep, error in
            if let rep = rep {
                self.thumb = rep.nsImage
            }
        }
    }

    private var metaLine: String {
        var parts: [String] = []
        switch t.kind {
        case .fileIn:  parts.append("Received")
        case .fileOut: parts.append("Sent")
        case .clipboard: parts.append("Clipboard")
        case .url: parts.append("URL")
        case .notif: parts.append("Notification")
        case .call: parts.append("Call")
        }
        if t.bytesTotal > 0 {
            parts.append(ByteCountFormatter.string(fromByteCount: t.bytesTotal, countStyle: .file))
        }
        let formatter = RelativeDateTimeFormatter()
        formatter.unitsStyle = .short
        parts.append(formatter.localizedString(for: t.ts, relativeTo: Date()))
        return parts.joined(separator: " · ")
    }

    private var iconName: String {
        let ext = (t.name as NSString).pathExtension.lowercased()
        switch t.kind {
        case .clipboard: return "doc.on.clipboard"
        case .url: return "link"
        case .notif: return "bell.badge"
        case .call: return "phone.fill"
        case .fileIn, .fileOut:
            switch ext {
            case "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "raw": return "photo"
            case "mp4", "mov", "avi", "mkv", "webm": return "film"
            case "mp3", "aac", "wav", "flac", "m4a", "ogg": return "music.note"
            case "pdf": return "doc.text"
            case "doc", "docx", "txt", "rtf", "md": return "doc.text.fill"
            case "xls", "xlsx", "csv": return "tablecells"
            case "zip", "rar", "7z", "tar", "gz": return "doc.zipper"
            default: return t.kind == .fileIn ? "arrow.down.doc" : "arrow.up.doc"
            }
        }
    }

    private var iconColor: Color {
        let ext = (t.name as NSString).pathExtension.lowercased()
        switch t.kind {
        case .clipboard: return .indigo
        case .url: return .blue
        case .notif: return .orange
        case .call: return .green
        case .fileIn, .fileOut:
            switch ext {
            case "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "raw": return Color(red: 0.55, green: 0.36, blue: 0.96)
            case "mp4", "mov", "avi", "mkv", "webm": return .red
            case "mp3", "aac", "wav", "flac", "m4a", "ogg": return Color(red: 0.96, green: 0.62, blue: 0.04)
            case "pdf": return .red
            case "doc", "docx", "txt", "rtf", "md": return Color(red: 0.23, green: 0.51, blue: 0.96)
            case "xls", "xlsx", "csv": return Color(red: 0.06, green: 0.73, blue: 0.49)
            case "zip", "rar", "7z", "tar", "gz": return Color(red: 0.96, green: 0.62, blue: 0.04)
            default: return .gray
            }
        }
    }
}

struct StatusPill: View {
    let state: TransferRecord.State

    var body: some View {
        Text(label)
            .font(.system(size: 9, weight: .semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(color.opacity(0.12))
            .clipShape(Capsule())
    }

    private var label: String {
        switch state {
        case .done: return "Done"
        case .failed: return "Failed"
        case .declined: return "Declined"
        case .pending: return "Pending"
        case .inProgress: return "In progress"
        }
    }

    private var color: Color {
        switch state {
        case .done: return .green
        case .failed: return .red
        case .declined: return .orange
        default: return .blue
        }
    }
}