import CoreBridge
import SwiftUI

// Small pieces shared by several screens: marks on rows, menus, the sleep timer and sound buttons.

/// The heart and the download state at the end of a song's row.
struct SongMarks: View {
    @Environment(AppModel.self) private var model
    let track: Track
    var hover: Bool

    var body: some View {
        let liked = model.likes.has(track.id)
        HStack(spacing: 4) {
            if hover || liked {
                Button { model.likes.toggle(track) } label: {
                    Image(systemName: liked ? "heart.fill" : "heart").contentTransition(.symbolEffect(.replace))
                }
                .buttonStyle(IconButton(size: 12, active: liked, tint: model.palette.accent.color))
                .help(liked ? "Unlike" : "Like")
            }
            switch model.downloads.mark(track.id) {
            case .done: Image(systemName: "arrow.down.circle.fill").font(.system(size: 12)).foregroundStyle(.ink3).help("Downloaded")
            case .loading: ProgressRing(value: model.downloads.progress, size: 13)
            case .waiting: Image(systemName: "clock").font(.system(size: 11)).foregroundStyle(.ink3).help("Waiting to download")
            case .failed: Image(systemName: "exclamationmark.arrow.circlepath").font(.system(size: 11)).foregroundStyle(.warn).help("The download didn't work")
            case nil: EmptyView()
            }
        }
        .frame(width: 46, alignment: .trailing)
    }
}

struct ProgressRing: View {
    @Environment(AppModel.self) private var model
    var value: Double
    var size: CGFloat
    var body: some View {
        ZStack {
            Circle().stroke(.veil(0.18), lineWidth: 2)
            Circle().trim(from: 0, to: max(0.03, value)).stroke(model.palette.accent.color, style: .init(lineWidth: 2, lineCap: .round))
                .rotationEffect(.degrees(-90)).animation(motion(.easeOut(duration: 0.3)), value: value)
        }
        .frame(width: size, height: size)
    }
}

/// What follows the pointer while a song is dragged.
struct DragChip: View {
    let track: Track
    var body: some View {
        HStack(spacing: 8) {
            ArtworkView(url: track.thumbnail, size: 28, corner: 5)
            Text(track.title).font(.system(size: 12.5, weight: .semibold)).lineLimit(1)
        }
        .padding(6).padding(.trailing, 6)
        .background(.regularMaterial, in: .rect(cornerRadius: 9))
    }
}

/// Covers rise a little under the pointer.
struct CardLift: ViewModifier {
    var on: Bool
    func body(content: Content) -> some View {
        content.scaleEffect(on && prefs.motion ? 1.02 : 1).animation(motion(.spring(response: 0.35, dampingFraction: 0.7)), value: on)
    }
}

/// "Add to Playlist" with the playlists on this Mac.
struct AddToMenu: View {
    let tracks: [Track]
    let model: AppModel
    var body: some View {
        Menu("Add to Playlist") {
            Button("New Playlist…") { model.asking = .newPlaylist(tracks) }
            if !model.playlists.all.isEmpty { Divider() }
            ForEach(model.playlists.all) { p in Button(p.name) { model.addTo(p.id, tracks) } }
        }
    }
}

/// What can be done with a whole album or playlist without opening it.
struct PageMenu: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let id: PageId

    var body: some View {
        Button("Play") { with { player.play(tracks: $0.tracks) } }
        Button("Shuffle") { with { player.shufflePlay($0.tracks) } }
        Button("Play Next") { with { player.playNext($0.tracks) } }
        Button("Add to Queue") { with { player.addToQueue($0.tracks) } }
        Divider()
        Button("Save to My Playlists") { with { save($0) } }
        Button("Download") { with { model.download($0) } }
        Button("Save Files to Music Folder") { with { model.downloads.add($0.tracks, copyTo: $0.title) } }
    }

    private func save(_ p: Page) {
        let id = model.playlists.create(p.title, p.tracks)
        model.say("Saved “\(p.title)” with \(songs(p.tracks.count)).", "Show") { model.selection = .local(id) }
    }

    private func with(_ f: @escaping (Page) -> Void) {
        Task {
            do {
                let p = try await model.allTracks(id)
                if p.tracks.isEmpty { model.say("There are no songs in it.") } else { f(p) }
            } catch let e as CoreError { if !e.isCancelled { model.banner = Banner(kind: .warning, text: e.message) } } catch {}
        }
    }
}

// MARK: - Sleep timer

struct SleepChoices: View {
    let player: PlayerController
    var body: some View {
        if player.sleep != nil {
            Button("Turn Off") { player.setSleep(minutes: nil) }
            Divider()
        }
        ForEach([5, 15, 30, 45, 60, 90], id: \.self) { m in
            Button(m < 60 ? "\(m) Minutes" : m == 60 ? "1 Hour" : "1½ Hours") { player.setSleep(minutes: m) }
        }
        Button("End of This Song") { player.setSleep(minutes: 0) }
    }
}

struct SleepButton: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    var size: CGFloat

    var body: some View {
        Menu { SleepChoices(player: player) } label: {
            Image(systemName: player.sleep == nil ? "moon" : "moon.fill")
        }
        .menuStyle(.button)
        .buttonStyle(IconButton(size: size, active: player.sleep != nil, tint: model.palette.accent.color))
        .menuIndicator(.hidden)
        .fixedSize()
        .help(hint)
    }

    private var hint: String {
        switch player.sleep {
        case nil: "Sleep timer"
        case .endOfSong: "Stops at the end of this song"
        case .at(let d): "Stops at \(d.formatted(date: .omitted, time: .shortened))"
        }
    }
}

// MARK: - Sound

struct SoundButton: View {
    @Environment(AppModel.self) private var model
    var size: CGFloat = 13
    @State private var open = false

    var body: some View {
        let on = !SoundShape(prefs).isPlain || prefs.speed != 1
        Button { open.toggle() } label: { Image(systemName: "slider.vertical.3") }
            .buttonStyle(IconButton(size: size, active: on, tint: model.palette.accent.color))
            .help("Equalizer, speed and fades")
            .popover(isPresented: $open, arrowEdge: .top) {
                SoundPanel()
                    .environment(model)
                    .padding(18)
                    .frame(width: 380)
                    .tint(model.palette.accent.color)
            }
    }
}

/// The quick version of Settings › Sound.
struct SoundPanel: View {
    @Bindable private var store = PrefStore.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("Equalizer").font(.system(size: 15, weight: .semibold))
                Spacer()
                PresetMenu()
                Toggle("Equalizer", isOn: $store.now.eqOn).labelsHidden().toggleStyle(.switch)
            }
            EqCurve().frame(height: 150).opacity(store.now.eqOn ? 1 : 0.45)
            Amount("Bass", value: $store.now.bass, in: 0...1, text: "\(Int(store.now.bass * 100))%", rest: 0).disabled(!store.now.eqOn)
            Amount("Louder", value: $store.now.boost, in: 0...10, text: String(format: "+%.0f dB", store.now.boost), rest: 0).disabled(!store.now.eqOn)
            Divider()
            Amount("Speed", value: $store.now.speed, in: 0.5...2, text: times(store.now.speed), rest: 1)
            Amount("Pitch", value: $store.now.pitch, in: 0.5...2, text: times(store.now.pitch), rest: 1)
        }
    }
}

func times(_ v: Double) -> String { String(format: "%.2f×", v) }

/// A named slider with its value; double-click the value to put it back.
struct Amount: View {
    let title: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let text: String
    let rest: Double

    init(_ title: String, value: Binding<Double>, in range: ClosedRange<Double>, text: String, rest: Double) {
        (self.title, _value, self.range, self.text, self.rest) = (title, value, range, text, rest)
    }

    var body: some View {
        HStack(spacing: 12) {
            Text(title).frame(width: 58, alignment: .leading)
            Slider(value: Binding(get: { value }, set: { v in
                // Close to the resting value is the resting value.
                value = abs(v - rest) < (range.upperBound - range.lowerBound) * 0.02 ? rest : v
            }), in: range)
            .accessibilityLabel(title)
            Text(text).font(.callout.monospacedDigit()).foregroundStyle(.secondary).frame(width: 52, alignment: .trailing)
                .onTapGesture(count: 2) { value = rest }
                .help("Double-click to reset")
        }
    }
}

struct PresetMenu: View {
    @Bindable private var store = PrefStore.shared
    var body: some View {
        let name = eqPresets.first { $0.gains == store.now.eq }?.name ?? "Custom"
        Menu(name) {
            ForEach(eqPresets, id: \.name) { p in
                Button(p.name) {
                    withAnimation(motion(.spring(response: 0.4, dampingFraction: 0.75))) {
                        store.now.eq = p.gains
                        store.now.eqOn = true
                    }
                }
            }
        }
        .fixedSize()
    }
}

/// The equalizer as the curve it makes: five beads to drag up and down.
struct EqCurve: View {
    @Bindable private var store = PrefStore.shared
    @State private var held: Int?
    private let names = ["60", "230", "910", "3.6k", "14k"]

    var body: some View {
        GeometryReader { geo in
            let w = geo.size.width, h = geo.size.height - 20, inset: CGFloat = 26
            let x = { (i: Int) in inset + (w - inset * 2) * CGFloat(i) / 4 }
            let y = { (g: Double) in h / 2 - CGFloat(g / 12) * (h / 2 - 12) }
            let points = store.now.eq.indices.map { CGPoint(x: x($0), y: y(store.now.eq[$0])) }
            ZStack(alignment: .topLeading) {
                RoundedRectangle(cornerRadius: 14, style: .continuous).fill(.primary.opacity(0.05)).frame(height: h)
                Path { p in p.move(to: .init(x: 0, y: h / 2)); p.addLine(to: .init(x: w, y: h / 2)) }
                    .stroke(.primary.opacity(0.15), style: .init(lineWidth: 1, dash: [3, 4]))
                EqLine(gains: store.now.eq, inset: inset, foot: true).fill(.tint.opacity(0.16)).frame(height: h)
                    .clipShape(.rect(cornerRadius: 14))
                EqLine(gains: store.now.eq, inset: inset, foot: false).stroke(.tint, style: .init(lineWidth: 2.5, lineCap: .round)).frame(height: h)
                ForEach(points.indices, id: \.self) { i in
                    ZStack {
                        Circle().fill(.white).opacity(held == i ? 0.15 : 1).shadow(color: .black.opacity(0.35), radius: 3, y: 1)
                        if held == i { Circle().fill(.clear).glassEffect(.clear, in: .circle) }
                    }
                    .frame(width: held == i ? 26 : 16, height: held == i ? 26 : 16)
                    .animation(motion(.spring(response: 0.25, dampingFraction: 0.65)), value: held)
                    .overlay(alignment: .top) {
                        if held == i {
                            Text(String(format: "%+.0f", store.now.eq[i])).font(.system(size: 11, weight: .semibold).monospacedDigit()).fixedSize().offset(y: points[i].y < 30 ? 30 : -17)
                        }
                    }
                    .position(points[i])
                    .accessibilityElement()
                    .accessibilityLabel("\(names[i]) hertz")
                    .accessibilityValue(String(format: "%.0f decibels", store.now.eq[i]))
                    .accessibilityAdjustableAction { d in set(i, store.now.eq[i] + (d == .increment ? 1 : -1)) }
                    Text(names[i]).font(.system(size: 10.5)).foregroundStyle(.secondary).position(x: points[i].x, y: h + 12)
                }
            }
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { g in
                    let i = held ?? points.indices.min { abs(points[$0].x - g.startLocation.x) < abs(points[$1].x - g.startLocation.x) }!
                    held = i
                    set(i, Double((h / 2 - g.location.y) / (h / 2 - 12)) * 12)
                }
                .onEnded { _ in held = nil })
        }
    }

    private func set(_ i: Int, _ v: Double) {
        store.now.eq[i] = min(max((v * 2).rounded() / 2, -12), 12)
        if !store.now.eqOn { store.now.eqOn = true }
    }
}

private struct EqLine: Shape {
    var gains: [Double]
    var inset: CGFloat
    var foot: Bool

    nonisolated func path(in r: CGRect) -> Path {
        let pts = gains.indices.map { CGPoint(x: inset + (r.width - inset * 2) * CGFloat($0) / 4, y: r.height / 2 - CGFloat(gains[$0] / 12) * (r.height / 2 - 12)) }
        var p = Path()
        p.move(to: CGPoint(x: 0, y: pts[0].y))
        p.addLine(to: pts[0])
        for i in 1..<pts.count {
            let mid = (pts[i - 1].x + pts[i].x) / 2
            p.addCurve(to: pts[i], control1: .init(x: mid, y: pts[i - 1].y), control2: .init(x: mid, y: pts[i].y))
        }
        p.addLine(to: CGPoint(x: r.width, y: pts.last!.y))
        if foot {
            p.addLine(to: CGPoint(x: r.width, y: r.height / 2))
            p.addLine(to: CGPoint(x: 0, y: r.height / 2))
            p.closeSubpath()
        }
        return p
    }
}

// MARK: - Questions

/// Naming a playlist, or bringing one in from a link.
struct AskingSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let asking: Asking
    @State private var text = ""
    @State private var error: String?
    @State private var busy = false
    @FocusState private var focused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(title).font(.system(size: 17, weight: .semibold))
            if case .fromLink = asking {
                Text("Copy the link of a playlist or album in YouTube or YouTube Music. Its songs become a playlist on this Mac.")
                    .font(.callout).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
            }
            TextField(isLink ? "music.youtube.com/playlist…" : "Name", text: $text)
                .textFieldStyle(.roundedBorder).controlSize(.large).focused($focused)
                .onSubmit(go)
            if let error { Text(error).font(.callout).foregroundStyle(.warn) }
            HStack {
                Spacer()
                if busy { ProgressView().controlSize(.small) }
                Button("Cancel", role: .cancel) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(verb, action: go).keyboardShortcut(.defaultAction).disabled(text.trimmingCharacters(in: .whitespaces).isEmpty || busy)
            }
        }
        .padding(22)
        .frame(width: 400)
        .onAppear {
            focused = true
            switch asking {
            case .rename(let p): text = p.name
            case .fromLink:
                if let c = NSPasteboard.general.string(forType: .string), MusicLink.read(c) != nil { text = c }
            case .newPlaylist: break
            }
        }
    }

    private var isLink: Bool { if case .fromLink = asking { true } else { false } }
    private var title: String {
        switch asking {
        case .newPlaylist(let t): t.isEmpty ? "New playlist" : "New playlist with \(songs(t.count))"
        case .rename: "Rename playlist"
        case .fromLink: "Add a playlist from a link"
        }
    }
    private var verb: String {
        switch asking {
        case .newPlaylist: "Create"
        case .rename: "Rename"
        case .fromLink: "Add"
        }
    }

    private func go() {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty, !busy else { return }
        switch asking {
        case .rename(let p):
            model.playlists.rename(p.id, t)
            dismiss()
        case .newPlaylist(let tracks):
            let id = model.playlists.create(t, tracks)
            dismiss()
            if tracks.isEmpty { model.selection = .local(id) } else {
                model.say("Added \(songs(tracks.count)) to “\(t)”.", "Show") { model.selection = .local(id) }
            }
        case .fromLink:
            guard case .page(let page)? = MusicLink.read(t), page.packKey != nil else {
                error = "That isn't a link to a YouTube playlist or album."
                return
            }
            busy = true
            error = nil
            Task {
                defer { busy = false }
                do {
                    let p = try await model.allTracks(page)
                    guard !p.tracks.isEmpty else { error = "There are no songs in it, or it's private."; return }
                    let id = model.playlists.create(p.title, p.tracks)
                    dismiss()
                    model.selection = .local(id)
                    model.say("Added “\(p.title)” with \(songs(p.tracks.count)).")
                } catch let e as CoreError { if !e.isCancelled { error = e.message } } catch {}
            }
        }
    }
}
