import CoreBridge
import SwiftUI

/// The floating player: a glass capsule tinted by the cover, with a thin accent progress line.
struct PlayerBar: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player

    var body: some View {
        HStack(spacing: 18) {
            nowPlaying.frame(minWidth: 210, maxWidth: 300, alignment: .leading)
            Spacer(minLength: 0)
            VStack(spacing: 6) {
                TransportControls(size: 14, playSize: 36)
                PlayerBarProgress(tint: model.palette.accent.color)
            }
            Spacer(minLength: 0)
            ViewThatFits(in: .horizontal) {
                sideControls(volume: true)
                sideControls(volume: false)
            }
            .frame(maxWidth: 270, alignment: .trailing)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .pane(22, tint: model.palette.base.color.opacity(PrefStore.shared.look.dark ? 0.55 : 0.4))
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { model.barFrame = $0 }
        .shadow(color: .black.opacity(PrefStore.shared.look.dark ? 0.35 : 0.14), radius: 24, y: 10)
        .contentShape(RoundedRectangle(cornerRadius: 22))
        .onTapGesture(count: 2) { if player.current != nil { model.nowPlayingOpen = true } }
        .frame(maxWidth: 1040)
        .padding(.horizontal, 20)
        .padding(.bottom, 16)
    }

    private func sideControls(volume: Bool) -> some View {
        let accent = model.palette.accent.color
        return HStack(spacing: 6) {
                Button { model.nowPlayingOpen = true } label: { Image(systemName: "quote.bubble") }
                    .buttonStyle(IconButton(size: 13))
                    .help("Lyrics and Now Playing (⌥⌘L)")
                Button { model.toggleInspector(.queue) } label: { Image(systemName: "list.bullet") }
                    .buttonStyle(IconButton(size: 13, active: model.inspector == .queue, tint: accent))
                    .help("Queue (⌥⌘U)")
                SoundButton()
                SleepButton(size: 13)
                DevicesButton()
            if volume {
                Image(systemName: player.volume == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                    .font(.system(size: 11)).foregroundStyle(.ink3).frame(width: 18)
                Scrubber(value: Double(player.volume), total: 1, tint: .ink1) { player.volume = Float($0) }
                    .frame(width: 84)
            }
        }
        .fixedSize()
    }

    @ViewBuilder private var nowPlaying: some View {
        if let t = player.current?.track {
            HStack(spacing: 12) {
                Button { model.nowPlayingOpen = true } label: {
                    ArtworkView(url: t.thumbnail, size: 48, corner: 8)
                        .shadow(color: model.palette.accent.color.opacity(0.35), radius: 10)
                        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { model.barCover = $0 }
                }
                .buttonStyle(.plain)
                .help("Open Now Playing")
                VStack(alignment: .leading, spacing: 2) {
                    Text(t.title).font(.system(size: 13, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                        .onTapGesture { model.nowPlayingOpen = true }
                    Text(t.artistLine).font(.system(size: 12)).foregroundStyle(.ink2).lineLimit(1)
                        .onTapGesture { if let id = t.artists.first?.id { model.openArtist(id) } }
                    StatusLine()
                }
                LikeButton()
            }
        } else {
            HStack(spacing: 12) {
                RoundedRectangle(cornerRadius: 8).fill(.veil(0.07)).frame(width: 48, height: 48)
                    .overlay(Image(systemName: "music.note").foregroundStyle(.ink3))
                Text("Pick something to play").font(.system(size: 12.5)).foregroundStyle(.ink2)
            }
        }
    }
}

/// Only the progress controls observe the playback clock.
private struct PlayerBarProgress: View {
    @Environment(PlayerController.self) private var player
    let tint: Color

    var body: some View {
        HStack(spacing: 10) {
            Text(formatTime(player.position)).timeLabel()
            Scrubber(value: player.position, total: player.duration, tint: tint, followsPlayback: player.status == .playing) {
                player.seek(to: $0)
            }
            .disabled(player.current == nil)
            Text(player.duration > 0 ? formatTime(player.duration) : "").timeLabel()
        }
        .frame(minWidth: 180, maxWidth: 420)
    }
}

extension Text {
    func timeLabel() -> some View {
        font(.system(size: 11).monospacedDigit()).foregroundStyle(.ink3).frame(width: 40)
    }
}

/// Loading, buffering or why it failed; nothing while playing or paused.
struct StatusLine: View {
    @Environment(PlayerController.self) private var player

    var body: some View {
        switch player.status {
        case .loading:
            Text("Loading…").font(.system(size: 11)).foregroundStyle(.ink3)
        case .buffering:
            Text("Buffering…").font(.system(size: 11)).foregroundStyle(.ink3)
        case .failed(let reason):
            Text(reason).font(.system(size: 11)).foregroundStyle(.warn).lineLimit(1).help(reason)
        default:
            EmptyView()
        }
    }
}

struct LikeButton: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    var size: CGFloat = 13

    var body: some View {
        Button { player.toggleLike() } label: {
            Image(systemName: player.liked ? "heart.fill" : "heart")
                .contentTransition(.symbolEffect(.replace))
        }
        .buttonStyle(IconButton(size: size, active: player.liked, tint: model.palette.accent.color))
        .help(player.liked ? "Unlike (⌘L)" : "Like (⌘L)")
        .disabled(player.current == nil)
    }
}

struct TransportControls: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    var size: CGFloat
    var playSize: CGFloat

    var body: some View {
        let accent = model.palette.accent.color
        HStack(spacing: size * 0.9) {
            Button { player.toggleShuffle() } label: { Image(systemName: "shuffle") }
                .buttonStyle(IconButton(size: size * 0.85, active: player.queue.shuffle, tint: accent))
                .help("Shuffle (⌥⌘S)")
            Button { player.previous() } label: { Image(systemName: "backward.fill") }
                .buttonStyle(IconButton(size: size))
                .help("Previous (⌘←)")
            do {
                let failed = if case .failed = player.status { true } else { false }
                Button { player.togglePlayPause() } label: {
                    ZStack {
                        Circle().fill(.ink1)
                        if player.status == .loading {
                            ProgressView().controlSize(playSize > 48 ? .regular : .small).colorScheme(PrefStore.shared.look.dark ? .light : .dark)
                        } else {
                            Image(systemName: failed ? "arrow.clockwise" : player.status.isActive ? "pause.fill" : "play.fill")
                                .font(.system(size: playSize * 0.4, weight: .bold))
                                .foregroundStyle(.onInk)
                                .offset(x: player.status.isActive ? 0 : playSize * 0.03)
                                .contentTransition(.symbolEffect(.replace))
                        }
                    }
                    .frame(width: playSize, height: playSize)
                    .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .help(failed ? "Try again (Space)" : "Play or pause (Space)")
                .disabled(player.current == nil && player.queue.entries.isEmpty)
            }
            Button { player.next() } label: { Image(systemName: "forward.fill") }
                .buttonStyle(IconButton(size: size))
                .help("Next (⌘→)")
            Button { player.cycleRepeat() } label: {
                Image(systemName: player.queue.repeat == .one ? "repeat.1" : "repeat")
            }
            .buttonStyle(IconButton(size: size * 0.85, active: player.queue.repeat != .off, tint: accent))
            .help("Repeat (⌥⌘R)")
        }
    }
}

/// A thin line that thickens on hover; drag or click to set.
struct Scrubber: View {
    let value: Double
    let total: Double
    var tint: Color
    var followsPlayback = false
    var onSeek: (Double) -> Void
    @State private var drag: Double?
    @State private var hover = false
    @State private var displayed: Double?
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        GeometryReader { geo in
            let shown = drag ?? (followsPlayback ? displayed : nil) ?? value
            let frac = total > 0 ? min(max(shown / total, 0), 1) : 0
            let h: CGFloat = hover || drag != nil ? 6 : 4
            ZStack(alignment: .leading) {
                Capsule().fill(.veil(0.16)).frame(height: h)
                Capsule().fill(tint).frame(width: max(h, geo.size.width * frac), height: h)
                if (hover || drag != nil) && enabled {
                    GlassThumb(held: drag != nil)
                        .offset(x: min(max(geo.size.width * frac - 11, -3), geo.size.width - 19))
                        .transition(.scale(scale: 0.4).combined(with: .opacity))
                }
            }
            .frame(height: geo.size.height)
            .contentShape(Rectangle())
            .gesture(
                DragGesture(minimumDistance: 0)
                    .onChanged { g in
                        guard enabled, total > 0 else { return }
                        drag = min(max(g.location.x / geo.size.width, 0), 1) * total
                    }
                    .onEnded { _ in
                        if let d = drag { onSeek(d) }
                        drag = nil
                    }
            )
            .animation(motion(.spring(response: 0.28, dampingFraction: 0.75)), value: h)
            .animation(motion(.spring(response: 0.28, dampingFraction: 0.7)), value: drag != nil)
        }
        .frame(height: 14)
        .onHover { hover = $0 }
        .onChange(of: value, initial: true) { old, next in
            let tick = next > old && next - old < 1 && drag == nil
            withAnimation(followsPlayback && tick ? motion(.linear(duration: 0.24)) : nil) {
                displayed = next
            }
        }
    }
}

/// The slider's thumb: a white bead that turns to clear glass and swells while it is held.
struct GlassThumb: View {
    var held: Bool
    var body: some View {
        ZStack {
            Capsule().fill(.white).opacity(held ? 0 : 1).shadow(color: .black.opacity(0.3), radius: 3, y: 1)
            if held { Capsule().fill(.white.opacity(0.08)).glassEffect(.clear, in: .capsule) }
        }
        .frame(width: held ? 28 : 22, height: held ? 20 : 14)
        .offset(x: held ? -3 : 0)
        .allowsHitTesting(false)
    }
}

struct InspectorView: View {
    var body: some View {
        QueueView()
    }
}

struct QueueView: View {
    /// Inside the full player there is no panel behind it.
    var bare = false
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player

    var body: some View {
        let q = player.queue
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .lastTextBaseline) {
                Text("Queue").font(.display(22)).foregroundStyle(.ink1)
                Spacer()
                if !q.entries.isEmpty {
                    Menu {
                        Button("Save as a Playlist…") { model.asking = .newPlaylist(q.entries.map(\.track)) }
                        Button("Download All") { model.downloads.add(q.entries.map(\.track)) }
                    } label: { Image(systemName: "ellipsis") }
                    .menuStyle(.button).buttonStyle(IconButton(size: 12)).menuIndicator(.hidden).fixedSize()
                    Text("\(q.entries.count) songs").font(.system(size: 12)).foregroundStyle(.ink3)
                    Button("Clear") { player.clearQueue() }.buttonStyle(GhostPill()).controlSize(.small)
                }
            }
            .padding(.horizontal, 18)
            .padding(.top, 18)
            .padding(.bottom, 10)
            if q.entries.isEmpty {
                EmptyState(title: "Nothing queued",
                           message: "Right-click any song and choose Play Next or Add to Queue.")
            } else {
                ScrollViewReader { proxy in
                List {
                    ForEach(Array(q.entries.enumerated()), id: \.element.uid) { i, e in
                        TrackRow(track: e.track, showAlbum: false) { player.jump(e.uid) }
                            .opacity(q.current.map { i < Int($0) } == true ? 0.45 : 1)
                            .onTapGesture { player.jump(e.uid) }
                            .contextMenu {
                                Button("Play") { player.jump(e.uid) }
                                Button("Remove from Queue") { player.remove(e.uid) }
                                Divider()
                                Button(model.likes.has(e.track.id) ? "Unlike" : "Like") { model.likes.toggle(e.track) }
                                AddToMenu(tracks: [e.track], model: model)
                            }
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }
                    .onMove { from, to in
                        guard let f = from.first else { return }
                        player.move(from: f, to: to > f ? to - 1 : to)
                    }
                }
                .listStyle(.plain)
                .scrollContentBackground(.hidden)
                .task { if let c = player.current { proxy.scrollTo(c.uid, anchor: .center) } }
                }
            }
        }
        .background(model.palette.base.color.opacity(bare ? 0 : 0.35))
    }
}
