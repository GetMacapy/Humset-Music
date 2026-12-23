import AppKit
import CoreBridge
import SwiftUI

@main
struct HumsetMusicApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var model = AppModel()
    @AppStorage(MenuBarPrefs.shown) private var menuBar = true

    var body: some Scene {
        WindowGroup("Humset Music", id: "main") {
            ContentView()
                .environment(model)
                .environment(model.player)
                .frame(minWidth: 1000, minHeight: 640)
                .onAppear { delegate.model = model }
        }
        .defaultSize(width: 1180, height: 760)
        .commands { AppCommands(model: model) }

        Window("Sign In to YouTube Music", id: "signin") {
            SignInView()
                .environment(model)
                .frame(minWidth: 480, minHeight: 640)
        }
        .windowResizability(.contentMinSize)
        .restorationBehavior(.disabled)
        .defaultLaunchBehavior(.suppressed)

        MenuBarExtra(isInserted: $menuBar) {
            MenuBarPanel()
                .environment(model)
                .environment(model.player)
        } label: {
            MenuBarLabel(model: model)
        }
        .menuBarExtraStyle(.window)

        Settings {
            SettingsView()
                .environment(model)
                .environment(model.player)
        }
    }
}

/// Keeps playing with the window closed, and turns Space into play/pause when no
/// text field is being edited.
final class AppDelegate: NSObject, NSApplicationDelegate {
    var model: AppModel?
    private var monitor: Any?
    private var clickMonitor: Any?

    func applicationDidFinishLaunching(_ notification: Notification) {
        Updater.shared.start()
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard event.keyCode == 49, event.modifierFlags.intersection(.deviceIndependentFlagsMask).isEmpty,
                  !(NSApp.keyWindow?.firstResponder is NSText),
                  let model = self?.model
            else { return event }
            // In the menu bar's panel, Space is for the device it shows.
            if event.window is NSPanel { model.bridge.toggleShown() } else { model.player.togglePlayPause() }
            return nil
        }
        // A click anywhere outside the text being edited ends the editing, so the search
        // field lets go and Space plays and pauses again.
        clickMonitor = NSEvent.addLocalMonitorForEvents(matching: .leftMouseDown) { event in
            guard let window = event.window,
                  let editor = window.firstResponder as? NSTextView, editor.isFieldEditor,
                  let field = editor.delegate as? NSView
            else { return event }
            let p = field.convert(event.locationInWindow, from: nil)
            if !field.bounds.contains(p) { window.makeFirstResponder(nil) }
            return event
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool { false }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            for w in sender.windows where w.identifier?.rawValue.hasPrefix("main") == true {
                w.makeKeyAndOrderFront(nil)
                return false
            }
        }
        return true
    }

    func applicationWillTerminate(_ notification: Notification) {
        model?.player.willTerminate()
    }
}

struct AppCommands: Commands {
    let model: AppModel

    var body: some Commands {
        CommandGroup(replacing: .newItem) {
            Button("New Playlist…") { model.asking = .newPlaylist([]) }
                .keyboardShortcut("n", modifiers: .command)
            Button("Add Playlist from Link…") { model.asking = .fromLink }
            Divider()
            Button("Open Copied Link") { model.openCopiedLink() }
                .keyboardShortcut("o", modifiers: [.command, .shift])
        }
        CommandGroup(after: .appInfo) {
            Button("Check for Updates…") { Updater.shared.check() }
                .disabled(!Updater.shared.canCheck)
        }
        CommandGroup(after: .appSettings) {
            if model.signedIn {
                Button("Sign Out of YouTube Music") { model.signOut() }
            }
        }
        CommandMenu("Playback") {
            Button(model.player.status.isActive ? "Pause" : "Play") { model.player.togglePlayPause() }
            Button("Next") { model.player.next() }
                .keyboardShortcut(.rightArrow, modifiers: .command)
            Button("Previous") { model.player.previous() }
                .keyboardShortcut(.leftArrow, modifiers: .command)
            Button("Forward \(prefs.seekStep) Seconds") { model.player.skip(by: Double(prefs.seekStep)) }
                .keyboardShortcut(.rightArrow, modifiers: [.command, .option])
            Button("Back \(prefs.seekStep) Seconds") { model.player.skip(by: -Double(prefs.seekStep)) }
                .keyboardShortcut(.leftArrow, modifiers: [.command, .option])
            Divider()
            Button("Volume Up") { model.player.changeVolume(by: 0.1) }
                .keyboardShortcut(.upArrow, modifiers: .command)
            Button("Volume Down") { model.player.changeVolume(by: -0.1) }
                .keyboardShortcut(.downArrow, modifiers: .command)
            Divider()
            Toggle("Shuffle", isOn: Binding(get: { model.player.queue.shuffle }, set: { _ in model.player.toggleShuffle() }))
                .keyboardShortcut("s", modifiers: [.command, .option])
            Button(repeatLabel) { model.player.cycleRepeat() }
                .keyboardShortcut("r", modifiers: [.command, .option])
            Divider()
            Button(model.player.liked ? "Unlike Song" : "Like Song") { model.player.toggleLike() }
                .keyboardShortcut("l", modifiers: .command)
                .disabled(model.player.current == nil)
            Button("Start Radio from Song") {
                if let t = model.player.current?.track { model.player.startRadio(from: t) }
            }
            .disabled(model.player.current == nil)
            Divider()
            Menu("Sleep Timer") { SleepChoices(player: model.player) }
            Toggle("Equalizer", isOn: Binding(get: { prefs.eqOn }, set: { PrefStore.shared.now.eqOn = $0 }))
                .keyboardShortcut("e", modifiers: [.command, .option])
        }
        CommandGroup(after: .sidebar) {
            Button("Search") { model.selection = .search }
                .keyboardShortcut("f", modifiers: .command)
            Button("Home") { model.selection = .home }
                .keyboardShortcut("1", modifiers: .command)
            Button("Liked Songs") { model.selection = .liked }
                .keyboardShortcut("2", modifiers: .command)
            Button("History") { model.selection = .history }
                .keyboardShortcut("3", modifiers: .command)
            Button("Downloads") { model.selection = .downloads }
                .keyboardShortcut("4", modifiers: .command)
            Divider()
            Button("Show Queue") { model.toggleInspector(.queue) }
                .keyboardShortcut("u", modifiers: [.command, .option])
            Button("Now Playing and Lyrics") { model.toggleInspector(.lyrics) }
                .keyboardShortcut("l", modifiers: [.command, .option])
        }
    }

    private var repeatLabel: String {
        switch model.player.queue.repeat {
        case .off: "Repeat: Off"
        case .all: "Repeat: All"
        case .one: "Repeat: One"
        }
    }
}
