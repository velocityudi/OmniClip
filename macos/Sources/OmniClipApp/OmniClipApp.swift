import AppKit
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    let castManager = ScreenCastManager(config: ConfigStore().load())
    lazy var syncManager = ClipboardSyncManager(castManager: castManager)

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory)
        syncManager.attachCastManager(castManager)
        syncManager.start()
        castManager.startListening()
    }

    func applicationWillTerminate(_ notification: Notification) {
        castManager.stopListeningAndDisconnect()
        syncManager.stop()
    }
}

@main
struct OmniClipApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

    var body: some Scene {
        MenuBarExtra("OmniClip", systemImage: "doc.on.clipboard") {
            MenuBarPopoverView(
                manager: appDelegate.syncManager,
                castManager: appDelegate.castManager
            )
        }
        .menuBarExtraStyle(.window)

        Window("OmniClip — Phone Screen", id: "cast-window") {
            ScreenCastWindowView(castManager: appDelegate.castManager)
        }
        .defaultSize(width: 420, height: 820)
    }
}
