#if HUMSET_TEST
import AppKit
import CoreBridge
import SwiftUI

/// Only in test builds: runs a list of steps from a file and saves pictures of the app's own
/// windows, so screens can be checked without anyone at the keyboard.
enum TestDriver {
    static func start(_ m: AppModel) {
        guard let dir = Places.test else { return }
        let script = dir.appendingPathComponent("steps.txt")
        Task {
            while true {
                try? await Task.sleep(for: .milliseconds(300))
                guard let text = try? String(contentsOf: script, encoding: .utf8) else { continue }
                try? FileManager.default.removeItem(at: script)
                for line in text.split(separator: "\n").map(String.init) { await step(line, m, dir) }
                print("STEPS DONE"); fflush(stdout)
            }
        }
    }

    private static func say(_ s: String) { print(s); fflush(stdout) }

    private static func step(_ line: String, _ m: AppModel, _ dir: URL) async {
        let w = line.split(separator: " ", maxSplits: 1).map(String.init), a = w.count > 1 ? w[1] : ""
        switch w[0] {
        case "wait": try? await Task.sleep(for: .seconds(Double(a) ?? 1))
        case "shot": shoot(a, dir)
        case "go":
            m.selection = switch a {
            case "search": .search; case "home": .home; case "liked": .liked; case "playlists": .playlists; case "history": .history
            case "downloads": .downloads; default: m.playlists.all.first.map { .local($0.id) } ?? .home
            }
        case "query": m.query = a
        case "link": m.openLink(a)
        case "open": m.nowPlayingOpen = a == "1"
        case "queue": m.toggleInspector(.queue)
        case "side": UserDefaults.standard.set(a, forKey: "playerSide")
        case "settings": m.openSettings(SettingsPage(rawValue: a) ?? .appearance)
        case "prefs":
            if let o = try? JSONSerialization.jsonObject(with: Data(a.utf8)) as? [String: Any] {
                PrefStore.shared.now = Prefs(prefs.json.merging(o) { $1 })
            }
        case "size":
            let n = a.split(separator: " ").compactMap { Double($0) }
            main?.setContentSize(NSSize(width: n[0], height: n[1]))
        case "vol": m.player.volume = Float(a) ?? 0
        case "play":
            let p = try? await m.client.page(.history, policy: .cacheOnly)
            if let t = p?.tracks, !t.isEmpty { m.player.play(tracks: Array(t.prefix(12)), startAt: Int(a) ?? 0) }
        case "again": StreamCache.clear()
        case "id": m.player.play(tracks: m.player.queue.entries.map(\.track), startAt: Int(a) ?? 0)
        case "cut": m.player.simulateCut()
        case "toggle": m.player.togglePlayPause()
        case "offline": m.player.simulate(.Offline)
        case "refuse": m.player.simulate(.RateLimited(retryAfterSecs: UInt64(a) ?? 60))
        case "verify": m.player.simulate(.Helper(detail: "Sign in to confirm you're not a bot"))
        case "netchange": m.client.networkChanged(); m.player.networkChanged()
        case "pause": m.player.pause()
        case "resume": m.player.resume()
        case "next": m.player.next()
        case "seek": m.player.seek(to: Double(a) ?? 0)
        case "seekend": m.player.seek(to: m.player.duration - (Double(a) ?? 5))
        case "sleep": m.player.setSleep(minutes: Int(a))
        case "like": m.player.toggleLike()
        case "update": Updater.shared.check()
        case "windows": say("WINDOWS \(NSApp.windows.filter(\.isVisible).map { w in "\(w.title) \(buttons(w.contentView).map(\.title))" })")
        case "press":
            // A button in any window, by its title: Sparkle's own windows have no other way in.
            let b = NSApp.windows.filter(\.isVisible).flatMap { buttons($0.contentView) }.first { $0.title == a && $0.isEnabled }
            say("PRESS \(a): \(b != nil)")
            b?.performClick(nil)
        case "make": m.playlists.create(a, m.player.queue.entries.map(\.track))
        case "ask": m.asking = a == "link" ? .fromLink : .newPlaylist([])
        case "download": if let t = m.player.current?.track { m.downloads.add([t], copyTo: a == "copy" ? "" : nil) }
        case "undownload": if let t = m.player.current?.track { m.downloads.remove([t.id]) }
        case "state":
            let p = m.player
            say("STATE \(p.status) \(p.current?.track.title ?? "-") at \(String(format: "%.1f", p.positionNow)) of \(p.duration) queue \(p.queue.entries.count) liked \(p.liked) sleep \(String(describing: p.sleep)) start \(p.lastStartMs ?? -1) ms, sound \(p.probe) waiting \(p.waitingText) core quiet \(m.client.refusedFor()) \(p.plainText)")
            say("DL saved \(m.downloads.saved.count) queue \(m.downloads.queue.count) failed \(m.downloads.failed.map(\.reason)) hold \(String(describing: m.downloads.hold)) unsent \(m.likes.unsent.count) lists \(m.playlists.all.map { "\($0.name):\($0.tracks.count)" }) banner \(m.banner?.text ?? "-") helper \(m.helper?.ytdlpVersion ?? "-")")
        default: say("unknown step \(line)")
        }
    }

    private static var main: NSWindow? { NSApp.windows.first { $0.identifier?.rawValue.hasPrefix("main") == true } }

    private static func buttons(_ v: NSView?) -> [NSButton] {
        guard let v else { return [] }
        return ((v as? NSButton).map { [$0] } ?? []) + v.subviews.flatMap { buttons($0) }
    }

    private static func shoot(_ name: String, _ dir: URL) {
        let settings = name.hasPrefix("set"), sheet = name.hasPrefix("ask")
        let w = settings ? NSApp.windows.first { $0.isVisible && $0.identifier?.rawValue.contains("ettings") == true } : sheet ? main?.sheets.first : main
        guard let w else { return say("NO WINDOW for \(name): \(NSApp.windows.map { $0.identifier?.rawValue ?? "?" })") }
        // The app's own window as the screen shows it, glass included.
        typealias Shot = @convention(c) (CGRect, UInt32, UInt32, UInt32) -> Unmanaged<CGImage>?
        guard let f = dlsym(UnsafeMutableRawPointer(bitPattern: -2), "CGWindowListCreateImage"),
              let cg = unsafeBitCast(f, to: Shot.self)(.null, 1 << 3, UInt32(w.windowNumber), 1 | 1 << 4)?.takeRetainedValue() else { return say("NO IMAGE for \(name)") }
        let rep = NSBitmapImageRep(cgImage: cg), v = w.frame
        try? rep.representation(using: .jpeg, properties: [.compressionFactor: 0.85])?.write(to: dir.appendingPathComponent(name + ".jpg"))
        say("SHOT \(name) \(Int(v.width))x\(Int(v.height))")
    }
}
#endif
