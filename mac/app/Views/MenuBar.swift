import AppKit
import CoreBridge
import SwiftUI

/// Settings for the menu bar item.
enum MenuBarPrefs {
    static let shown = "menuBarShown"
    static let title = "menuBarTitle"
}

/// The logo in the menu bar, its dot lit while something plays, a phone beside it when
/// that's where it plays, and the song's name.
struct MenuBarLabel: View {
    let model: AppModel
    @AppStorage(MenuBarPrefs.title) private var showTitle = true

    var body: some View {
        let phone = model.bridge.shownPhone
        let active = phone?.isActive ?? model.player.status.isActive
        let track = phone.map { $0.state?.track } ?? model.player.current?.track
        Image(nsImage: Self.glyph(playing: active, phone: phone != nil && active))
        if showTitle, active, let t = track {
            Text(Self.short(t.title))
        }
    }

    private static func short(_ s: String) -> String {
        s.count > 26 ? s.prefix(25).trimmingCharacters(in: .whitespaces) + "…" : s
    }

    private static var glyphs: [String: NSImage] = [:]

    private static func glyph(playing: Bool, phone: Bool) -> NSImage {
        let key = "\(playing)\(phone)"
        if let g = glyphs[key] { return g }
        let symbol = phone ? NSImage(systemSymbolName: "smartphone", accessibilityDescription: nil)?
            .withSymbolConfiguration(.init(pointSize: 12, weight: .medium)) : nil
        let extra = symbol.map { $0.size.width + 3 } ?? 0
        let image = NSImage(size: NSSize(width: 17 + extra, height: 17), flipped: false) { _ in
            drawMark(in: NSRect(x: 1.5, y: 1.5, width: 14, height: 14), lit: playing)
            if let symbol { symbol.draw(in: NSRect(x: 20, y: (17 - symbol.size.height) / 2, width: symbol.size.width, height: symbol.size.height)) }
            return true
        }
        image.isTemplate = true
        image.accessibilityDescription = playing ? (phone ? "Humset Music, playing on your phone" : "Humset Music, playing") : "Humset Music"
        glyphs[key] = image
        return image
    }
}

/// The H of the logo: two pills and a dot. The dot is faint until something plays.
private func drawMark(in r: NSRect, lit: Bool) {
    let w = r.width * 164 / 544
    NSColor.black.set()
    for x in [r.minX, r.maxX - w] {
        NSBezierPath(roundedRect: NSRect(x: x, y: r.minY, width: w, height: r.height), xRadius: w / 2, yRadius: w / 2).fill()
    }
    NSColor.black.withAlphaComponent(lit ? 1 : 0.4).set()
    NSBezierPath(ovalIn: NSRect(x: r.midX - w / 2, y: r.midY - w / 2, width: w, height: w)).fill()
}

/// What one device plays, however it's reached, so the same controls work for both.
private struct Deck {
    var track: Track?
    var status: PlayerController.Status
    var duration: Double
    var volume: Double
    var position: () -> Double
    var toggle: () -> Void
    var next: () -> Void
    var previous: () -> Void
    var seek: (Double) -> Void
    var setVolume: (Double) -> Void
}

struct MenuBarPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    @Environment(\.openWindow) private var openWindow
    @Environment(\.openSettings) private var openSettings
    @State private var cover: Palette = .fallback
    private var palette: Palette { PrefStore.shared.lit(cover) }

    var body: some View {
        let d = deck
        VStack(spacing: 0) {
            song(d)
            if d.track != nil {
                controls(d).padding(.top, 14)
            }
            DeviceList { openSettings(); NSApp.activate() }
                .padding(.top, 16)
            HStack {
                Button("Open Humset Music") { openMain() }.buttonStyle(.plain)
                Spacer()
                Button { openSettings(); NSApp.activate() } label: { Image(systemName: "gearshape") }
                    .buttonStyle(.plain).help("Settings")
            }
            .font(.system(size: 12.5, weight: .medium))
            .foregroundStyle(.ink2)
            .padding(.horizontal, 4)
            .padding(.top, 14)
        }
        .padding(16)
        .frame(width: 328)
        .background { AmbientBackdrop(url: d.track?.thumbnail, palette: palette, lit: true) }
        .tint(palette.accent.color)
        .preferredColorScheme(PrefStore.shared.look.dark ? .dark : .light)
        .task(id: d.track?.thumbnail) {
            guard let url = d.track?.thumbnail else { return }
            let p = await Artwork.shared.palette(url)
            withAnimation(.easeInOut(duration: 0.6)) { cover = p }
        }
    }

    private var deck: Deck {
        let bridge = model.bridge
        if let p = bridge.shownPhone {
            return Deck(
                track: p.state?.track, status: .init(p.state), duration: p.state?.durationSecs ?? 0, volume: p.state?.volume ?? 0,
                position: { p.position },
                toggle: { bridge.send(p.isActive ? .pause : .play, to: p.id) },
                next: { bridge.send(.next, to: p.id) }, previous: { bridge.send(.previous, to: p.id) },
                seek: { bridge.send(.seek(secs: $0), to: p.id) }, setVolume: { bridge.send(.setVolume(level: $0), to: p.id) })
        }
        return Deck(
            track: player.current?.track, status: player.status, duration: player.duration, volume: Double(player.volume),
            position: { player.position },
            toggle: player.togglePlayPause, next: player.next, previous: player.previous,
            seek: player.seek, setVolume: { player.volume = Float($0) })
    }

    private func song(_ d: Deck) -> some View {
        HStack(spacing: 14) {
            ArtworkView(url: d.track?.thumbnail, size: 76, corner: 12)
                .shadow(color: palette.accent.color.opacity(0.35), radius: 14, y: 4)
            VStack(alignment: .leading, spacing: 3) {
                Text(d.track?.title ?? "Nothing playing").font(.display(15)).foregroundStyle(.ink1).lineLimit(2)
                Text(d.track?.artistLine ?? "Pick a song in Humset Music, here or on your phone.")
                    .font(.system(size: 12.5)).foregroundStyle(.ink2).lineLimit(d.track == nil ? 2 : 1)
                switch d.status {
                case .loading, .buffering: Text("Loading…").font(.system(size: 11.5)).foregroundStyle(.ink3)
                case .failed(let why): Text(why).font(.system(size: 11.5)).foregroundStyle(.warn).lineLimit(2).help(why)
                default: EmptyView()
                }
            }
            Spacer(minLength: 0)
        }
    }

    private func controls(_ d: Deck) -> some View {
        VStack(spacing: 10) {
            TimelineView(.periodic(from: .now, by: 0.5)) { _ in
                let at = d.position()
                HStack(spacing: 8) {
                    Text(formatTime(at)).timeLabel()
                    Scrubber(value: at, total: d.duration, tint: palette.accent.color, onSeek: d.seek)
                    Text(formatTime(d.duration)).timeLabel()
                }
            }
            HStack(spacing: 0) {
                HStack(spacing: 6) {
                    Image(systemName: d.volume == 0 ? "speaker.slash.fill" : "speaker.wave.1.fill")
                        .font(.system(size: 10)).foregroundStyle(.ink3).frame(width: 14)
                    Scrubber(value: d.volume, total: 1, tint: .veil(0.8), onSeek: d.setVolume)
                }
                .frame(width: 76)
                .accessibilityLabel("Volume")
                Spacer()
                Button(action: d.previous) { Image(systemName: "backward.fill") }
                    .buttonStyle(IconButton(size: 16)).help("Previous")
                Button(action: d.toggle) {
                    ZStack {
                        Circle().fill(.ink1)
                        Image(systemName: d.status.isFailed ? "arrow.clockwise" : d.status.isActive ? "pause.fill" : "play.fill")
                            .font(.system(size: 17, weight: .bold)).foregroundStyle(.onInk)
                            .offset(x: d.status.isActive ? 0 : 1.5)
                            .contentTransition(.symbolEffect(.replace))
                    }
                    .frame(width: 44, height: 44).contentShape(Circle())
                }
                .buttonStyle(.plain).padding(.horizontal, 10)
                .help(d.status.isActive ? "Pause" : "Play")
                Button(action: d.next) { Image(systemName: "forward.fill") }
                    .buttonStyle(IconButton(size: 16)).help("Next")
                Spacer()
                HStack(spacing: 2) {
                    if model.bridge.shownPhone == nil, let t = d.track {
                        Button { model.likes.toggle(t) } label: { Image(systemName: model.likes.has(t.id) ? "heart.fill" : "heart").contentTransition(.symbolEffect(.replace)) }
                            .buttonStyle(IconButton(size: 13, active: model.likes.has(t.id), tint: palette.accent.color))
                            .help(model.likes.has(t.id) ? "Unlike" : "Like")
                        SleepButton(size: 13)
                    }
                }
                .frame(width: 76, height: 30, alignment: .trailing)
            }
        }
    }

    private func openMain() {
        NSApp.activate()
        if let w = NSApp.windows.first(where: { $0.identifier?.rawValue.hasPrefix("main") == true }) {
            w.makeKeyAndOrderFront(nil)
        } else {
            openWindow(id: "main")
        }
    }
}

/// This Mac and each phone: what plays where, and a button to move it.
struct DeviceList: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    var pair: () -> Void
    @State private var paired: [PairedDevice] = []

    var body: some View {
        let b = model.bridge
        VStack(spacing: 8) {
            VStack(spacing: 0) {
                // The phone in view if it plays, else any that does, else whichever has a song ready.
                let source = b.shownPhone.flatMap { $0.isActive ? $0 : nil } ?? b.phones.first(where: \.isActive)
                    ?? b.shownPhone ?? b.phones.first(where: { $0.state?.track != nil })
                DeviceRow(icon: "laptopcomputer", name: "This Mac", line: line(player.status, player.current?.track),
                          active: player.status.isActive, shown: b.shown == .mac, moving: b.movingTo == .mac,
                          canMove: !player.status.isActive && source?.state?.track != nil && (source?.isActive == true || b.shown != .mac) && b.movingTo == nil,
                          look: { b.shown = .mac }, move: { if let source { b.playHere(from: source.id) } })
                ForEach(b.phones) { p in
                    Divider().opacity(0.35).padding(.leading, 46)
                    DeviceRow(icon: "smartphone", name: p.name, line: line(.init(p.state), p.state?.track),
                              active: p.isActive, shown: b.shown == .phone(p.id), moving: b.movingTo == .phone(p.id),
                              canMove: !p.isActive && player.current != nil && (player.status.isActive || b.shown == .mac) && b.movingTo == nil,
                              look: { b.shown = .phone(p.id) }, move: { b.play(on: p.id) })
                }
                ForEach(away, id: \.self) { name in
                    Divider().opacity(0.35).padding(.leading, 46)
                    DeviceRow(icon: "smartphone", name: name, line: "Not connected. Open Humset Music on it.", away: true)
                }
                if paired.isEmpty && b.phones.isEmpty {
                    Divider().opacity(0.35).padding(.leading, 46)
                    HStack {
                        Text("Control your phone from here").font(.system(size: 12.5)).foregroundStyle(.ink2)
                        Spacer()
                        Button("Pair…", action: pair).buttonStyle(MovePill())
                    }
                    .padding(.leading, 14).padding(.trailing, 10).padding(.vertical, 9)
                }
            }
            .background(RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.veil(0.07)))
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            if let n = b.notice {
                Text(n).font(.system(size: 11.5)).foregroundStyle(.warn).fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 4)
                    .task(id: n) {
                        try? await Task.sleep(for: .seconds(12))
                        if !Task.isCancelled, b.notice == n { b.notice = nil }
                    }
            }
        }
        .task(id: b.phones.map(\.id)) { paired = model.client.pairedDevices() }
        .task(id: b.phones.map { $0.state?.track?.id }) { b.getReady() }
    }

    private var away: [String] {
        let here = Set(model.bridge.phones.map(\.name))
        return Array(Set(paired.map(\.name)).subtracting(here)).sorted()
    }

    private func line(_ s: PlayerController.Status, _ t: Track?) -> String {
        guard let t else { return "Nothing playing" }
        return s.isActive ? t.title : "Paused"
    }
}

private struct DeviceRow: View {
    @Environment(AppModel.self) private var model
    let icon: String
    let name: String
    let line: String
    var active = false
    var shown = false
    var moving = false
    var canMove = false
    var away = false
    var look: () -> Void = {}
    var move: () -> Void = {}
    @State private var hover = false

    var body: some View {
        HStack(spacing: 10) {
            Button(action: look) {
                HStack(spacing: 12) {
                    Image(systemName: icon).font(.system(size: 15, weight: .medium))
                        .foregroundStyle(active ? AnyShapeStyle(.tint) : AnyShapeStyle(Color.ink2)).frame(width: 22)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(name).font(.system(size: 13, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                        Text(line).font(.system(size: 11.5)).foregroundStyle(.ink2).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(away)
            .accessibilityAddTraits(shown ? .isSelected : [])
            if moving {
                ProgressView().controlSize(.small)
            } else if active {
                EqualizerBars(playing: true, color: .veil(0.8))
            } else if canMove {
                Button("Play here", action: move).buttonStyle(MovePill())
            }
        }
        .padding(.leading, 12).padding(.trailing, 10)
        .frame(height: 48)
        .background(.veil(hover && !away ? 0.05 : 0))
        .opacity(away ? 0.6 : 1)
        .onHover { hover = $0 }
    }
}

private struct MovePill: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12, weight: .semibold)).foregroundStyle(.ink1)
            .padding(.horizontal, 11).padding(.vertical, 5)
            .background(Capsule().fill(.veil(configuration.isPressed ? 0.26 : 0.15)))
            .contentShape(Capsule())
    }
}

/// In the player bar: where the music plays, when a phone is connected.
struct DevicesButton: View {
    @Environment(AppModel.self) private var model
    @Environment(\.openSettings) private var openSettings
    @State private var open = false

    var body: some View {
        if !model.bridge.phones.isEmpty {
            let active = model.bridge.phones.contains(where: \.isActive)
            Button { open = true } label: { Image(systemName: "smartphone") }
                .buttonStyle(IconButton(size: 13, active: active, tint: model.palette.accent.color))
                .help(active ? "Playing on your phone" : "Play on your phone")
                .popover(isPresented: $open, arrowEdge: .top) {
                    DeviceList { openSettings() }.padding(12).frame(width: 300).tint(model.palette.accent.color)
                }
        }
    }
}

extension PlayerController.Status {
    init(_ s: LinkState?) {
        self = switch s?.status {
        case .loading: .loading
        case .playing: .playing
        case .paused: .paused
        case .buffering: .buffering
        case .failed: .failed(s?.message ?? "The song couldn't be played.")
        case .idle, nil: .idle
        }
    }
}
