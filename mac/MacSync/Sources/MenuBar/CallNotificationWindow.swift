import AppKit
import SwiftUI
import Combine

/**
 * A separate floating call-notification panel, independent of the menu-bar popover.
 * It appears whenever an active call arrives (incoming/ringing/connected/held)
 * and slides out when the call ends.
 */
@MainActor
final class CallNotificationWindowController: NSObject {
    private var window: NSPanel?
    private var hostingController: NSHostingController<CallNotificationView>?
    private var cancellable: AnyCancellable?

    override init() {
        super.init()
        cancellable = DeviceManager.shared.$activeCall
            .receive(on: DispatchQueue.main)
            .sink { [weak self] call in self?.handle(call) }
    }

    private func handle(_ call: ActiveCall?) {
        guard let call = call, call.state != .disconnected else {
            hide()
            return
        }
        show(call: call)
    }

    private func show(call: ActiveCall) {
        if window == nil { buildWindow() }
        guard let w = window, let hc = hostingController else { return }
        positionWindow(w)
        hc.rootView = CallNotificationView(dm: DeviceManager.shared)
        w.alphaValue = 0
        w.orderFrontRegardless()
        NSAnimationContext.runAnimationGroup { ctx in
            ctx.duration = 0.25
            w.animator().alphaValue = 1
        }
    }

    private func hide() {
        guard let w = window, w.alphaValue > 0 else { return }
        NSAnimationContext.runAnimationGroup { ctx in
            ctx.duration = 0.2
            w.animator().alphaValue = 0
        } completionHandler: {
            w.orderOut(nil)
        }
    }

    private func buildWindow() {
        let hc = NSHostingController(rootView: CallNotificationView(dm: DeviceManager.shared))
        hostingController = hc
        let panel = NSPanel(
            contentRect: NSRect(x: 0, y: 0, width: 360, height: 170),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.backgroundColor = .clear
        panel.isOpaque = false
        panel.level = .floating
        panel.collectionBehavior = [.canJoinAllSpaces, .ignoresCycle]
        panel.hasShadow = true
        panel.isMovableByWindowBackground = true
        panel.contentViewController = hc
        panel.contentView?.wantsLayer = true
        panel.contentView?.layer?.cornerRadius = 18
        panel.contentView?.layer?.masksToBounds = true
        window = panel
    }

    private func positionWindow(_ window: NSWindow) {
        guard let screen = NSScreen.main ?? NSScreen.screens.first else { return }
        let frame = screen.visibleFrame
        let padding: CGFloat = 20
        let x = frame.maxX - window.frame.width - padding
        let y = frame.maxY - window.frame.height - padding
        window.setFrameOrigin(NSPoint(x: x, y: y))
    }
}

// MARK: - SwiftUI content

struct CallNotificationView: View {
    @ObservedObject var dm: DeviceManager

    var body: some View {
        if let call = dm.activeCall {
            VStack(spacing: 16) {
                VStack(spacing: 3) {
                    Text(call.contactName ?? call.number)
                        .font(.title2).bold()
                        .lineLimit(1)
                    if call.contactName != nil && !call.number.isEmpty {
                        Text(call.number)
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Text(call.state.rawValue.capitalized)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                HStack(spacing: 20) {
                    if call.state == .incoming || call.state == .ringing {
                        Button(action: { dm.answerActiveCall() }) {
                            Image(systemName: "phone.fill")
                                .font(.title2)
                                .frame(width: 56, height: 56)
                                .background(Circle().fill(.green))
                                .foregroundStyle(.white)
                        }
                        .buttonStyle(.plain)
                    }

                    if call.state == .connected || call.state == .held {
                        Button(action: { dm.toggleCallMute() }) {
                            Image(systemName: call.muted ? "mic.slash.fill" : "mic.fill")
                                .font(.title2)
                                .frame(width: 56, height: 56)
                                .background(Circle().fill(.orange))
                                .foregroundStyle(.white)
                        }
                        .buttonStyle(.plain)

                        Button(action: { dm.toggleSpeaker() }) {
                            Image(systemName: dm.speakerOn ? "speaker.wave.3.fill" : "speaker.fill")
                                .font(.title2)
                                .frame(width: 56, height: 56)
                                .background(Circle().fill(.blue))
                                .foregroundStyle(.white)
                        }
                        .buttonStyle(.plain)
                    }

                    Button(action: {
                        call.state == .connected || call.state == .held
                            ? dm.endActiveCall()
                            : dm.declineActiveCall()
                    }) {
                        Image(systemName: "phone.down.fill")
                            .font(.title2)
                            .frame(width: 56, height: 56)
                            .background(Circle().fill(.red))
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(20)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background(.ultraThinMaterial)
        } else {
            EmptyView()
        }
    }
}
