import AppKit
import CoreBridge
import SwiftUI
import UniformTypeIdentifiers

/// The whole window given to the song. It opens out of the player bar: the glass grows to fill
/// the window while the cover travels from the bar to its place, and closes the same way.
struct NowPlayingView: View, Animatable {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    /// 0 is the player bar, 1 the whole window.
    var progress: Double
    @State private var place = CGRect.zero
    @AppStorage("playerSide") private var side = Side.lyrics

    enum Side: String { case lyrics, queue }

    nonisolated var animatableData: Double {
        get { MainActor.assumeIsolated { progress } }
        set { MainActor.assumeIsolated { progress = newValue } }
    }

    var body: some View {
        GeometryReader { geo in
            let p = min(max(progress, 0), 1)
            let whole = CGRect(origin: .zero, size: geo.size)
            let bar = model.barFrame.width > 0 ? model.barFrame : whole
            let open = bar.toward(whole, p)
            ZStack(alignment: .topLeading) {
                AmbientBackdrop(url: player.current?.track.thumbnail, palette: model.coverPalette, strength: 1.7, lit: true)
                    .overlay { model.coverPalette.base.color.opacity(0.5 * (1 - p)) }
                content(geo.size, flying: p < 1)
                    .opacity(ramp(p, 0.35, 0.95))
                    .offset(y: (1 - p) * 26)
                if p < 1, place.width > 0, model.barCover.width > 0 {
                    let at = model.barCover.toward(place, p)
                    FlyingCover(url: player.current?.track.thumbnail, rect: at, radius: 8 + (targetRadius - 8) * p)
                }
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .mask(alignment: .topLeading) {
                RoundedRectangle(cornerRadius: 22 - 12 * p, style: .continuous)
                    .frame(width: open.width, height: open.height)
                    .offset(x: open.minX, y: open.minY)
            }
            .opacity(ramp(p, 0, 0.1))
        }
        .ignoresSafeArea()
        .onAppear { stayAwake(prefs.keepScreenOn) }
        .onDisappear { stayAwake(false) }
    }

    private var targetRadius: Double {
        switch prefs.cover { case .deck: corner(16); case .full: 0; case .vinyl: place.width / 2 }
    }

    private func ramp(_ v: Double, _ from: Double, _ to: Double) -> Double { min(max((v - from) / (to - from), 0), 1) }

    @ViewBuilder
    private func content(_ size: CGSize, flying: Bool) -> some View {
        let url = player.current?.track.thumbnail
        let full = prefs.cover == .full
        let art = min(size.height * 0.5, size.width * 0.34, 460)
        ZStack(alignment: .topTrailing) {
            if full {
                // The cover fills the left side and melts into the window.
                WideCover(url: url)
                    .frame(width: size.width * 0.52, height: size.height)
                    .mask(LinearGradient(stops: [.init(color: .black, location: 0.55), .init(color: .clear, location: 1)], startPoint: .leading, endPoint: .trailing))
                    .overlay(LinearGradient(colors: [.clear, model.coverPalette.base.color.opacity(0.9)], startPoint: .center, endPoint: .bottom)
                        .mask(LinearGradient(colors: [.black, .clear], startPoint: .leading, endPoint: .trailing)))
                    .measured { place = $0 }
                    .opacity(flying ? 0 : 1)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            HStack(alignment: .center, spacing: 60) {
                VStack(alignment: .leading, spacing: 24) {
                    switch prefs.cover {
                    case .full: Spacer()
                    case .deck:
                        ArtworkView(url: url, size: art, corner: 16)
                            .shadow(color: .black.opacity(PrefStore.shared.look.dark ? 0.5 : 0.22), radius: 40, y: 24)
                            .scaleEffect(player.status.isActive || !prefs.motion ? 1 : 0.94)
                            .animation(motion(.spring(response: 0.5, dampingFraction: 0.7)), value: player.status.isActive)
                            .measured { place = $0 }
                            .opacity(flying ? 0 : 1)
                    case .vinyl:
                        Vinyl(url: url, size: art, spinning: player.status == .playing, label: { place = $0 }, hideLabel: flying)
                    }
                    details
                }
                .frame(width: art)
                .padding(.bottom, full ? 12 : 0)

                VStack(spacing: 6) {
                    HStack {
                        Spacer()
                        Picker("Show", selection: $side) {
                            Text("Lyrics").tag(Side.lyrics)
                            Text("Up next").tag(Side.queue)
                        }
                        .pickerStyle(.segmented).labelsHidden().fixedSize()
                        Spacer()
                    }
                    switch side {
                    case .lyrics: LyricsPanel().frame(maxWidth: .infinity, maxHeight: .infinity)
                    case .queue: QueueView(bare: true).frame(maxWidth: 560, maxHeight: .infinity)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .padding(.horizontal, 60)
            .padding(.top, 54)
            .padding(.bottom, 40)

            Button { model.nowPlayingOpen = false } label: { Image(systemName: "chevron.down") }
                .buttonStyle(IconButton(size: 15))
                .keyboardShortcut(.cancelAction)
                .help("Close (Esc)")
                .padding(.top, 12)
                .padding(.trailing, 16)
        }
        .frame(width: size.width, height: size.height)
    }

    @ViewBuilder private var details: some View {
        if let t = player.current?.track {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(t.title).font(.display(26)).foregroundStyle(.ink1).lineLimit(2).minimumScaleFactor(0.6)
                        HStack(spacing: 8) {
                            Text(t.artistLine).font(.system(size: 15)).foregroundStyle(.ink2).lineLimit(1)
                            StatusLine()
                        }
                            .onTapGesture {
                                guard let id = t.artists.first?.id else { return }
                                model.nowPlayingOpen = false
                                model.openArtist(id)
                            }
                    }
                    Spacer()
                    LikeButton(size: 17)
                    Menu { trackMenu([t], player: player, model: model) } label: { Image(systemName: "ellipsis") }
                        .menuStyle(.button).buttonStyle(IconButton(size: 15)).menuIndicator(.hidden).fixedSize()
                }
                NowPlayingProgress(song: t.id, tint: model.coverPalette.accent.color)
                TransportControls(size: 20, playSize: 62)
                    .frame(maxWidth: .infinity)
                HStack(spacing: 8) {
                    Button { player.skip(by: -Double(prefs.seekStep)) } label: { Image(systemName: "gobackward.\(step)") }
                        .buttonStyle(IconButton(size: 14)).help("Back \(prefs.seekStep) seconds (⌥⌘←)")
                    Button { player.skip(by: Double(prefs.seekStep)) } label: { Image(systemName: "goforward.\(step)") }
                        .buttonStyle(IconButton(size: 14)).help("Forward \(prefs.seekStep) seconds (⌥⌘→)")
                    if prefs.volumeBar {
                        Image(systemName: player.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                            .font(.system(size: 11)).foregroundStyle(.ink3).frame(width: 20)
                        Scrubber(value: Double(player.volume), total: 1, tint: .ink1) { player.volume = Float($0) }
                    } else { Spacer() }
                    SoundButton(size: 14)
                    SleepButton(size: 14)
                    DevicesButton()
                }
            }
        } else {
            Text("Nothing playing").font(.display(26)).foregroundStyle(.ink2)
        }
    }

    /// The symbols come in these steps only.
    private var step: Int { [5, 10, 15, 30].contains(prefs.seekStep) ? prefs.seekStep : 10 }

    private static var awake: NSObjectProtocol?
    private func stayAwake(_ on: Bool) {
        if let a = Self.awake { ProcessInfo.processInfo.endActivity(a); Self.awake = nil }
        if on { Self.awake = ProcessInfo.processInfo.beginActivity(options: [.idleDisplaySleepDisabled, .userInitiatedAllowingIdleSystemSleep], reason: "The player is open") }
    }
}

private struct NowPlayingProgress: View {
    @Environment(PlayerController.self) private var player
    let song: String
    let tint: Color

    var body: some View {
        let position = player.position, total = player.duration
        VStack(spacing: 6) {
            SongScrubber(song: song, value: position, total: total, tint: tint, playing: player.status == .playing) {
                player.seek(to: $0)
            }
            HStack {
                Text(formatTime(position))
                Spacer()
                Text(total > 0 ? "-" + formatTime(max(0, total - position)) : "")
            }
            .font(.system(size: 11.5).monospacedDigit())
            .foregroundStyle(.ink3)
        }
    }
}

private extension CGRect {
    func toward(_ o: CGRect, _ k: Double) -> CGRect {
        CGRect(x: minX + (o.minX - minX) * k, y: minY + (o.minY - minY) * k, width: width + (o.width - width) * k, height: height + (o.height - height) * k)
    }
}

private extension View {
    /// Tells where the view sits in the window.
    func measured(_ f: @escaping (CGRect) -> Void) -> some View {
        onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { f($0) }
    }
}

/// The cover on its way between the bar and the player.
private struct FlyingCover: View {
    let url: String?
    let rect: CGRect
    let radius: Double

    var body: some View {
        WideCover(url: url)
            .frame(width: rect.width, height: rect.height)
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .shadow(color: .black.opacity(0.35), radius: 24, y: 12)
            .offset(x: rect.minX, y: rect.minY)
            .allowsHitTesting(false)
    }
}

/// The cover, filling whatever space it is given.
private struct WideCover: View {
    let url: String?
    @State private var image: NSImage?
    var body: some View {
        GeometryReader { g in
            if let image {
                Image(nsImage: image).resizable().interpolation(.high).aspectRatio(contentMode: .fill)
                    .frame(width: g.size.width, height: g.size.height).clipped()
            }
        }
        .task(id: url) {
            guard let url else { image = nil; return }
            let i = await Artwork.shared.image(url, pixels: 1200)
            withAnimation(.easeOut(duration: 0.3)) { image = i }
        }
    }
}

/// The cover as the label of a record that turns while the song plays.
private struct Vinyl: View {
    let url: String?
    let size: CGFloat
    let spinning: Bool
    let label: (CGRect) -> Void
    let hideLabel: Bool
    @State private var turned = 0.0
    @State private var since: Date?

    var body: some View {
        ZStack {
            Circle().fill(Color(white: 0.05))
            ForEach(0..<9, id: \.self) { i in
                Circle().stroke(.white.opacity(i % 3 == 0 ? 0.09 : 0.045), lineWidth: 1).padding(size * (0.02 + Double(i) * 0.027))
            }
            TimelineView(.animation(paused: !spinning || !prefs.motion)) { ctx in
                let angle = turned + (since.map { ctx.date.timeIntervalSince($0) } ?? 0) * 200
                ArtworkView(url: url, size: size * 0.46, circle: true)
                    .rotationEffect(.degrees(angle.truncatingRemainder(dividingBy: 360)))
                    .opacity(hideLabel ? 0 : 1)
            }
            Circle().fill(Color(white: 0.05)).frame(width: size * 0.03)
            // Light stays still while the record turns under it.
            Circle().fill(AngularGradient(colors: [.clear, .white.opacity(0.13), .clear, .clear, .white.opacity(0.1), .clear, .clear], center: .center))
        }
        .frame(width: size, height: size)
        .background { Color.clear.frame(width: size * 0.46, height: size * 0.46).measured(label) }
        .shadow(color: .black.opacity(0.45), radius: 34, y: 20)
        .onChange(of: spinning, initial: true) { _, on in
            if let s = since { turned += Date().timeIntervalSince(s) * 200 }
            since = on ? .now : nil
        }
    }
}

/// The song's own scrubber: a line, a wave that moves while it plays, or bars.
private struct SongScrubber: View {
    let song: String
    let value: Double
    let total: Double
    let tint: Color
    let playing: Bool
    let onSeek: (Double) -> Void
    @State private var drag: Double?

    var body: some View {
        if prefs.scrub == .line {
            Scrubber(value: value, total: total, tint: tint, followsPlayback: playing, onSeek: onSeek)
        } else {
            GeometryReader { geo in
                let k = total > 0 ? min(max((drag ?? value) / total, 0), 1) : 0
                let wave = prefs.scrub == .wave
                let bars = wave ? [] : heights
                TimelineView(.animation(minimumInterval: 1 / 60, paused: !wave || !playing || !prefs.motion)) { ctx in
                    Canvas { c, size in
                        let mid = size.height / 2, x = size.width * k
                        if wave {
                            let t = ctx.date.timeIntervalSinceReferenceDate * 3
                            var p = Path()
                            p.move(to: .init(x: 0, y: mid))
                            for i in stride(from: 0, through: max(0, x), by: 2) {
                                p.addLine(to: .init(x: i, y: mid + sin(i / 9 - t) * 4 * min(1, (x - i) / 24, i / 12)))
                            }
                            var rest = Path()
                            rest.move(to: .init(x: x, y: mid)); rest.addLine(to: .init(x: size.width, y: mid))
                            c.stroke(rest, with: .color(.veil(0.18)), style: .init(lineWidth: 4, lineCap: .round))
                            c.stroke(p, with: .color(tint), style: .init(lineWidth: 4, lineCap: .round))
                            c.fill(Path(ellipseIn: .init(x: min(max(x - 6, 0), size.width - 12), y: mid - 6, width: 12, height: 12)), with: .color(tint))
                        } else {
                            let n = Int(size.width / 5)
                            for i in 0..<n {
                                let h = 5 + bars[i % bars.count] * (size.height - 5), at = CGFloat(i) * 5
                                c.fill(Path(roundedRect: .init(x: at, y: mid - h / 2, width: 3, height: h), cornerRadius: 1.5), with: .color(at < x ? tint : .veil(0.2)))
                            }
                        }
                    }
                }
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 0)
                    .onChanged { if total > 0 { drag = min(max($0.location.x / geo.size.width, 0), 1) * total } }
                    .onEnded { _ in if let d = drag { onSeek(d) }; drag = nil })
            }
            .frame(height: 26)
            .accessibilityElement()
            .accessibilityLabel("Position")
            .accessibilityValue(formatTime(value))
        }
    }

    /// The same bars every time for the same song. They stand for it; they aren't measured from it.
    private var heights: [CGFloat] {
        var seed = song.utf8.reduce(UInt64(5381)) { $0 &* 33 &+ UInt64($1) }
        return (0..<97).map { i in
            seed = seed &* 6364136223846793005 &+ 1442695040888963407
            let r = Double(seed >> 40) / Double(1 << 24)
            return 0.18 + 0.82 * r * (0.55 + 0.45 * sin(Double(i) / 6))
        }
    }
}

/// Synced lyrics light up line by line and follow the song; click a line to jump there.
/// The version menu above them switches to other uploads (another script, romanized,
/// a different source) or a file, and can show any script in Latin letters.
struct LyricsPanel: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    @State private var lyrics: Lyrics?
    @State private var lines: [String] = []
    @State private var pinned = false
    @State private var state: LoadState = .idle
    @State private var picking = false
    @State private var activeLine: Int?
    private var inLatin: Bool { prefs.lyricsInLatin }
    private var big: CGFloat { switch prefs.lyricSize { case .small: 23; case .medium: 30; case .large: 38 } }

    enum LoadState: Equatable { case idle, loading, none, failed(String), ready }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if player.current != nil && state != .loading { toolbar }
            Group {
                switch state {
                case .idle:
                    EmptyState(title: "Nothing playing", message: "Lyrics for the current song show up here.")
                case .loading:
                    LoadingView()
                case .none:
                    EmptyState(title: "No lyrics found",
                               message: "Neither YouTube Music nor LRCLIB has lyrics for this song. Search LRCLIB by other words, or open a lyrics file.") {
                        Button("Find lyrics…") { picking = true }.buttonStyle(GhostPill())
                    }
                case .failed(let m):
                    ErrorView(message: m)
                case .ready:
                    if let lyrics { body(lyrics) }
                }
            }
        }
        .task(id: "\(player.current?.track.id ?? "")#\(model.syncGeneration)") {
            guard let id = player.current?.track.id else { state = .idle; return }
            state = .loading
            lyrics = nil
            picking = false
            do {
                let l = try await model.client.lyrics(id)
                show(l)
                pinned = model.client.lyricsPinned(id)
            } catch let e as CoreError {
                if !e.isCancelled { state = .failed(e.message) }
            } catch {}
        }
        .onChange(of: inLatin) { _, _ in lines = display(lyrics) }
    }

    private func show(_ l: Lyrics?) {
        if lyrics?.lines != l?.lines { activeLine = nil }
        lyrics = l
        lines = display(l)
        state = l == nil ? .none : .ready
    }

    /// The lines as shown: in Latin letters when asked and the lyrics use another script.
    private func display(_ l: Lyrics?) -> [String] {
        guard let l else { return [] }
        let raw = l.lines.map(\.text)
        guard inLatin, l.isNonLatin else { return raw }
        return raw.map { $0.applyingTransform(.toLatin, reverse: false)?
            .applyingTransform(.stripDiacritics, reverse: false) ?? $0 }
    }

    private var toolbar: some View {
        HStack(spacing: 8) {
            Button { picking.toggle() } label: {
                HStack(spacing: 6) {
                    Image(systemName: "text.quote")
                    Text(label).lineLimit(1)
                    Image(systemName: "chevron.down").font(.system(size: 9, weight: .bold))
                }
            }
            .buttonStyle(GhostPill())
            .help("Choose other lyrics for this song")
            .popover(isPresented: $picking, arrowEdge: .bottom) {
                if let t = player.current?.track {
                    LyricsPicker(track: t, current: lyrics, pinned: pinned) { chosen, isPinned in
                        pinned = isPinned
                        show(chosen)
                        picking = false
                    }
                    .environment(model)
                }
            }
            if lyrics?.isNonLatin == true {
                Button { PrefStore.shared.now.lyricsInLatin.toggle() } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "character.textbox")
                        Text(inLatin ? "Original script" : "Latin letters")
                    }
                }
                .buttonStyle(GhostPill())
                .help("Spell the lyrics out in Latin letters, made on this Mac")
            }
            Spacer()
        }
        .padding(.top, 4)
        .padding(.bottom, 6)
    }

    private var label: String {
        guard let l = lyrics else { return "Find lyrics" }
        var parts = [l.scriptName, l.synced ? "Synced" : "Not synced"]
        if pinned { parts.append("chosen by you") }
        return parts.joined(separator: ", ")
    }

    @ViewBuilder
    private func body(_ l: Lyrics) -> some View {
        let fade = LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black, location: 0.1),
                                          .init(color: .black, location: 0.82), .init(color: .clear, location: 1)],
                                  startPoint: .top, endPoint: .bottom)
        if l.synced {
            let active = activeLine
            ScrollViewReader { proxy in
                ScrollView(showsIndicators: false) {
                    LazyVStack(alignment: .leading, spacing: 22) {
                        Color.clear.frame(height: 140)
                        ForEach(Array(l.lines.enumerated()), id: \.offset) { i, line in
                            let isActive = i == active
                            let past = active.map { i < $0 } ?? false
                            let text = i < lines.count ? lines[i] : line.text
                            Text(text.isEmpty ? "♪" : text)
                                .font(.system(size: big, weight: .bold))
                                .foregroundStyle(.veil(isActive ? 0.97 : past ? 0.3 : 0.4))
                                .scaleEffect(isActive ? 1 : 0.97, anchor: .leading)
                                .animation(motion(.spring(duration: 0.5)), value: active)
                                .frame(maxWidth: 620, alignment: .leading)
                                .id(i)
                                .contentShape(Rectangle())
                                .onTapGesture { player.seek(to: Double(line.startMs) / 1000) }
                        }
                        source(l)
                        Color.clear.frame(height: 220)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .mask(fade)
                .background { LyricPosition(lines: l.lines, active: $activeLine) }
                .onChange(of: active, initial: true) { _, a in
                    guard let a else { return }
                    withAnimation(motion(.spring(duration: 0.6))) { proxy.scrollTo(a, anchor: UnitPoint(x: 0, y: 0.38)) }
                }
            }
        } else {
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 8) {
                    Color.clear.frame(height: 40)
                    ForEach(Array(lines.enumerated()), id: \.offset) { _, line in
                        Text(line.isEmpty ? " " : line)
                            .font(.system(size: big * 0.7, weight: .semibold))
                            .foregroundStyle(.ink1.opacity(0.85))
                    }
                    source(l)
                    Color.clear.frame(height: 80)
                }
                .frame(maxWidth: 620, alignment: .leading)
                .textSelection(.enabled)
            }
            .mask(fade)
        }
    }

    private func source(_ l: Lyrics) -> some View {
        Text("Lyrics from \(l.source)\(l.synced ? "" : " (not synced to the song)")")
            .font(.system(size: 12)).foregroundStyle(.ink3).padding(.top, 18)
    }
}

/// A clock tick changes the lyrics view only when a different line becomes active.
private struct LyricPosition: View {
    @Environment(PlayerController.self) private var player
    let lines: [LyricLine]
    @Binding var active: Int?

    var body: some View {
        Color.clear
            .onChange(of: player.position, initial: true) { _, position in update(position) }
            .onChange(of: lines) { _, _ in update(player.position) }
            .accessibilityHidden(true)
    }

    private func update(_ position: Double) {
        let now = UInt64(max(0, position) * 1000) + 200
        let line = lines.lastIndex { $0.startMs <= now }
        if active != line { active = line }
    }
}

/// Every version on offer for the song, a search of LRCLIB, and opening a file.
private struct LyricsPicker: View {
    @Environment(AppModel.self) private var model
    let track: Track
    let current: Lyrics?
    let pinned: Bool
    var chose: (Lyrics?, Bool) -> Void
    @State private var versions: [LyricsVersion]?
    @State private var error: String?
    @State private var query = ""
    @State private var searched: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
                TextField("Search LRCLIB, e.g. title and artist", text: $query)
                    .textFieldStyle(.plain)
                    .onSubmit { Task { await load(query) } }
                if searched != nil {
                    Button("Back") { query = ""; Task { await load(nil) } }.buttonStyle(.link)
                }
            }
            .padding(12)
            Divider()
            ScrollView {
                VStack(alignment: .leading, spacing: 2) {
                    if searched == nil {
                        row(title: "Automatic", detail: "Synced lyrics when there are some, otherwise YouTube Music's.",
                            badges: [], on: !pinned) {
                            try? model.client.setLyrics(track.id, nil)
                            Task {
                                let l = try? await model.client.lyrics(track.id)
                                chose(l ?? nil, false)
                            }
                        }
                    }
                    if let versions {
                        if versions.isEmpty {
                            Text(searched == nil ? "No other versions found." : "Nothing on LRCLIB matched “\(searched!)”.")
                                .font(.callout).foregroundStyle(.secondary).padding(12)
                        }
                        ForEach(Array(versions.enumerated()), id: \.offset) { _, v in
                            row(title: v.preview.isEmpty ? v.title : v.preview,
                                detail: "\(v.title), \(v.artist) · \(v.source)\(v.durationSecs.map { " · " + formatTime(Double($0)) } ?? "")",
                                badges: [v.script] + (v.synced ? ["Synced"] : []),
                                on: pinned && current == v.lyrics) {
                                try? model.client.setLyrics(track.id, v.lyrics)
                                chose(v.lyrics, true)
                            }
                        }
                    } else if let error {
                        Text(error).font(.callout).foregroundStyle(.secondary).padding(12)
                    } else {
                        HStack { Spacer(); ProgressView().controlSize(.small); Spacer() }.padding(20)
                    }
                }
                .padding(6)
            }
            // A scroll view in a popover shrinks to nothing unless given a height.
            .frame(height: min(440, CGFloat((versions?.count ?? 1) + (searched == nil ? 1 : 0)) * 74 + 16))
            Divider()
            HStack {
                Button("Open a lyrics file…", action: openFile)
                Spacer()
                Text(".lrc or .txt").font(.caption).foregroundStyle(.secondary)
            }
            .padding(12)
        }
        .frame(width: 420)
        .task { await load(nil) }
    }

    private func load(_ q: String?) async {
        let q = q?.trimmingCharacters(in: .whitespaces)
        searched = (q?.isEmpty ?? true) ? nil : q
        versions = nil
        error = nil
        do {
            versions = try await model.client.lyricsVersions(track.id, query: searched)
        } catch let e as CoreError {
            if !e.isCancelled { error = e.message }
        } catch {}
    }

    private func openFile() {
        let panel = NSOpenPanel()
        panel.allowedContentTypes = [.plainText, .init(filenameExtension: "lrc") ?? .plainText]
        panel.allowsMultipleSelection = false
        guard panel.runModal() == .OK, let url = panel.url else { return }
        do {
            let text = try String(contentsOf: url, encoding: .utf8)
            let l = try model.client.importLyrics(track.id, text: text, name: url.lastPathComponent)
            chose(l, true)
        } catch let e as CoreError {
            error = e.message
        } catch {
            self.error = "Couldn't read \(url.lastPathComponent): \(error.localizedDescription)"
        }
    }

    private func row(title: String, detail: String, badges: [String], on: Bool, action: @escaping () -> Void) -> some View {
        PickerRow(title: title, detail: detail, badges: badges, on: on, action: action)
    }
}

private struct PickerRow: View {
    let title: String
    let detail: String
    let badges: [String]
    let on: Bool
    let action: () -> Void
    @State private var hover = false

    var body: some View {
        Button(action: action) {
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "checkmark").font(.system(size: 11, weight: .bold))
                    .opacity(on ? 1 : 0).padding(.top, 3)
                VStack(alignment: .leading, spacing: 4) {
                    HStack(spacing: 5) {
                        ForEach(badges, id: \.self) { b in
                            Text(b).font(.system(size: 10.5, weight: .semibold))
                                .padding(.horizontal, 6).padding(.vertical, 2)
                                .background(Capsule().fill(.quaternary))
                        }
                    }
                    Text(title).font(.system(size: 13, weight: .medium)).lineLimit(2)
                    Text(detail).font(.system(size: 11)).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            .padding(8)
            .background(RoundedRectangle(cornerRadius: 7).fill(hover ? AnyShapeStyle(.quaternary) : AnyShapeStyle(.clear)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hover = $0 }
    }
}

extension Lyrics {
    /// True when most letters are outside the Latin alphabet.
    var isNonLatin: Bool { scriptName != "Latin" }

    var scriptName: String {
        var counts: [String: Int] = [:]
        for line in lines.prefix(40) {
            for u in line.text.unicodeScalars where u.properties.isAlphabetic {
                let name: String = switch u.value {
                case 0x41...0x24F, 0x1E00...0x1EFF: "Latin"
                case 0x0A00...0x0A7F: "Gurmukhi"
                case 0x0900...0x097F: "Devanagari"
                case 0x0600...0x06FF, 0x0750...0x077F, 0xFB50...0xFDFF, 0xFE70...0xFEFF: "Arabic script"
                case 0x0980...0x09FF: "Bengali"
                case 0x0A80...0x0AFF: "Gujarati"
                case 0x0B80...0x0BFF: "Tamil"
                case 0x0C00...0x0C7F: "Telugu"
                case 0x0C80...0x0CFF: "Kannada"
                case 0x0D00...0x0D7F: "Malayalam"
                case 0x0400...0x04FF: "Cyrillic"
                case 0x3040...0x30FF: "Japanese"
                case 0xAC00...0xD7AF: "Korean"
                case 0x4E00...0x9FFF: "Chinese characters"
                default: "Other"
                }
                counts[name, default: 0] += 1
            }
        }
        return counts.max { $0.value < $1.value }?.key ?? "Latin"
    }
}
