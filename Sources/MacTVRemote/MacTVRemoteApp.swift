import AppKit
import SwiftUI

@main
struct MacTVRemoteApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @StateObject private var model = RemoteModel()
    @StateObject private var updater = Updater()
    @AppStorage("sidebarCollapsed") private var isCollapsed = false

    var body: some Scene {
        Window("Mac TV Remote", id: "main") {
            RootView(model: model, isCollapsed: $isCollapsed)
                .task { await updater.checkQuietly() }
                .alert(updater.alert?.title ?? "", isPresented: Binding(get: { updater.alert != nil }, set: { if !$0 { updater.alert = nil } })) {
                    if updater.alert?.canInstall == true {
                        Button("Update and Restart") { updater.install() }
                        Button("Later", role: .cancel) {}
                    } else {
                        Button("OK") {}
                    }
                } message: {
                    Text(updater.alert?.message ?? "")
                }
        }
        .windowStyle(.hiddenTitleBar)
        .defaultSize(width: 1100, height: 700)
        .commands {
            CommandGroup(after: .appInfo) {
                Button(updater.menuTitle) { updater.check() }.disabled(updater.isWorking)
            }
            CommandGroup(after: .sidebar) {
                Button(isCollapsed ? "Show Sidebar" : "Hide Sidebar") { isCollapsed.toggle() }
                    .keyboardShortcut("s", modifiers: [.command, .control])
            }
        }
    }
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { true }
}
