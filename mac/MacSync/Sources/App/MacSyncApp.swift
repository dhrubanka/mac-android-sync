import SwiftUI
import AppKit

@main
struct MacSyncApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    var body: some Scene {
        Settings {
            SettingsView().environmentObject(AppSettings.shared)
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var coordinator: MenuBarCoordinator?

    func applicationDidFinishLaunching(_ note: Notification) {
        DeviceIdentity.shared.ensure()
        let dm = DeviceManager.shared
        dm.bootstrap()
        coordinator = MenuBarCoordinator()
        NSApp.setActivationPolicy(.accessory)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        return false
    }
}

struct SettingsView: View {
    @EnvironmentObject var settings: AppSettings

    var portString: Binding<String> {
        Binding(get: { String(settings.port) }, set: { settings.port = UInt16($0) ?? 47191 })
    }

    var body: some View {
        Form {
            Section("Network") {
                LabeledContent("Listen Port") {
                    TextField("47191", text: portString).frame(width: 80)
                }
            }
            Section("Files") {
                Toggle("Auto-accept incoming files", isOn: $settings.autoAcceptFiles)
                Toggle("Auto-accept images", isOn: $settings.autoAcceptImages)
                HStack { Text("Download folder"); TextField("", text: $settings.downloadFolder) }
            }
            Section("Buffer history") {
                Toggle("Enable shared buffer history", isOn: $settings.bufferEnabled)
            }
        }
        .formStyle(.grouped)
        .frame(width: 480, height: 320)
    }
}