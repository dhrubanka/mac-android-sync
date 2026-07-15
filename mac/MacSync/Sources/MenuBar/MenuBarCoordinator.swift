import SwiftUI
import AppKit
import UniformTypeIdentifiers

/// Menu bar status item with a popover for status, devices, transfer log, settings,
/// and a drop target for files (drag-onto-icon → FileOffer to the active peer).
@MainActor
final class MenuBarCoordinator: NSObject, NSMenuDelegate {
    private let statusItem: NSStatusItem
    private var popover: NSPopover?
    private let callNotification = CallNotificationWindowController()

    override init() {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        super.init()
        if let b = statusItem.button {
            b.image = NSImage(systemSymbolName: "arrow.triangle.2.circlepath", accessibilityDescription: "MacSync")
            b.target = self
            b.action = #selector(toggle(_:))
            registerDragTypes(on: b)
        }
    }

    private func registerDragTypes(on button: NSButton) {
        button.registerForDraggedTypes([.fileURL])
    }

    @objc private func toggle(_ sender: Any) {
        if let p = popover, p.isShown { p.performClose(nil); return }
        let p = NSPopover()
        p.behavior = .transient
        p.contentSize = NSSize(width: 380, height: 420)
        p.contentViewController = NSHostingController(rootView: MenuView().environmentObject(DeviceManager.shared))
        p.show(relativeTo: statusItem.button!.bounds, of: statusItem.button!, preferredEdge: .minY)
        popover = p
    }

    // Drag-onto-icon file send
    func sendDroppedFiles(to peerId: String) {
        // wired via MenuView onDrop handler; kept here for symmetry / future extension
    }
}