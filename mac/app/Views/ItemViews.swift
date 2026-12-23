import CoreBridge
import SwiftUI

func formatTime(_ s: Double) -> String {
    guard s.isFinite, s >= 0 else { return "0:00" }
    let t = Int(s.rounded(.down))
    return t >= 3600 ? String(format: "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60) : String(format: "%d:%02d", t / 60, t % 60)
}

/// Horizontal inset shared by every page.
let pageInset: CGFloat = 32

extension Item {
    var id: String {
        switch self {
        case .song(let t): "s:" + t.id
        case .album(let a): "a:" + a.id
        case .artist(let a): "r:" + a.id
        case .playlist(let p): "p:" + p.id
        }
    }

    var summary: Summary? {
        switch self {
        case .song: nil
        case .album(let a), .artist(let a), .playlist(let a): a
        }
    }

    var route: Route? {
        switch self {
        case .song: nil
        case .album(let a): .page(.album(id: a.id))
        case .artist(let a): .page(.artist(id: a.id))
        case .playlist(let p): .page(.playlist(id: p.id))
        }
    }

    var pageId: PageId? {
        if case .page(let id) = route { id } else { nil }
    }

    var track: Track? {
        if case .song(let t) = self { t } else { nil }
    }

    var isArtist: Bool { if case .artist = self { true } else { false } }
}

// MARK: - Track rows

/// A song list without table chrome: one click plays.
struct TrackList: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let tracks: [Track]
    var numbered = true
    var showArtwork = true
    var showAlbum = true
    /// The playlist on this Mac these songs are in, to take one out of it.
    var playlist: String?
    var play: (Int) -> Void

    var body: some View {
        LazyVStack(spacing: 2) {
            ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                TrackRow(track: t, number: numbered ? i + 1 : nil, showArtwork: showArtwork,
                         showAlbum: showAlbum) { play(i) }
                    .onTapGesture { play(i) }
                    .draggable(SongDrag([t])) { DragChip(track: t) }
                    .contextMenu { trackMenu([t], player: player, model: model, playlist: playlist, index: i, count: tracks.count) }
            }
        }
    }
}

struct TrackRow: View {
    @Environment(PlayerController.self) private var player
    @Environment(AppModel.self) private var model
    let track: Track
    var number: Int?
    var showArtwork = true
    var showAlbum = true
    var selected = false
    var onPlay: (() -> Void)?
    @State private var hover = false

    var body: some View {
        let isCurrent = player.current?.track.id == track.id
        let dead = track.unavailable || player.unavailable.contains(track.id)
        let accent = model.palette.accent.color
        HStack(spacing: 14) {
            // Number, or a play button on hover, or bars for the song playing now.
            ZStack {
                if isCurrent && !hover {
                    EqualizerBars(playing: player.status == .playing, color: accent)
                } else if hover, let onPlay {
                    Button(action: onPlay) { Image(systemName: "play.fill") }
                        .buttonStyle(.plain)
                        .font(.system(size: 12))
                        .foregroundStyle(.ink1)
                } else if let number {
                    Text("\(number)").font(.system(size: 13).monospacedDigit()).foregroundStyle(.ink3)
                }
            }
            .frame(width: 24)

            if showArtwork {
                ArtworkView(url: track.thumbnail, size: prefs.density == .compact ? 32 : 40, corner: 6)
            }
            VStack(alignment: .leading, spacing: 3) {
                HStack(spacing: 5) {
                    Text(track.title)
                        .font(.system(size: 13.5, weight: .medium))
                        .foregroundStyle(isCurrent ? accent : .ink1)
                        .lineLimit(1)
                    if track.explicit {
                        Text("E").font(.system(size: 9, weight: .bold)).foregroundStyle(.onInk)
                            .frame(width: 13, height: 13)
                            .background(RoundedRectangle(cornerRadius: 3).fill(.ink3))
                    }
                }
                Text(track.artistLine).font(.system(size: 12.5)).foregroundStyle(.ink2).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if showAlbum, let album = track.album?.name {
                Text(album).font(.system(size: 12.5)).foregroundStyle(.ink3).lineLimit(1)
                    .frame(maxWidth: 240, alignment: .leading)
            }
            SongMarks(track: track, hover: hover)
            if dead {
                Image(systemName: "exclamationmark.circle").foregroundStyle(.warn)
                    .help("This song can't be played here.")
            }
            Text(track.durationSecs.map { formatTime(Double($0)) } ?? "")
                .font(.system(size: 12.5).monospacedDigit())
                .foregroundStyle(.ink3)
                .frame(width: 44, alignment: .trailing)
        }
        .padding(.horizontal, 12)
        .frame(height: (showArtwork ? 56 : 48) - (prefs.density == .compact ? 12 : 0))
        .background(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .fill(.veil(selected ? 0.11 : hover ? 0.06 : 0))
        )
        .opacity(dead ? 0.45 : 1)
        .contentShape(Rectangle())
        .onHover { inside in
            hover = inside
            // Look the link up early when the pointer rests on a row.
            guard inside else { return }
            let id = track.id
            Task {
                try? await Task.sleep(for: .milliseconds(400))
                if hover, player.onDisk(id) == nil { player.client.prepare([id]) }
            }
        }
    }
}

/// Menu items for one or more songs.
@MainActor @ViewBuilder
func trackMenu(_ tracks: [Track], player: PlayerController, model: AppModel, playlist: String? = nil, index: Int = 0, count: Int = 0) -> some View {
    if !tracks.isEmpty {
        Button("Play") { player.play(tracks: tracks) }
        Button("Play Next") { player.playNext(tracks) }
        Button("Add to Queue") { player.addToQueue(tracks) }
        if tracks.count == 1, let t = tracks.first {
            Button("Start Radio") { player.startRadio(from: t) }
        }
        Divider()
        if tracks.count == 1, let t = tracks.first {
            Button(model.likes.has(t.id) ? "Unlike" : "Like") { model.likes.toggle(t) }
        }
        AddToMenu(tracks: tracks, model: model)
        if let playlist, let t = tracks.first {
            if index > 0 { Button("Move Up") { model.playlists.moveTrack(index, to: index - 1, in: playlist) } }
            if index < count - 1 { Button("Move Down") { model.playlists.moveTrack(index, to: index + 1, in: playlist) } }
            Button("Remove from Playlist") {
                guard let old = model.playlists[playlist] else { return }
                model.playlists.remove(t.id, from: playlist)
                model.say("Removed “\(t.title)”.", "Undo") { model.playlists.setTracks(old.tracks, of: playlist) }
            }
        }
        Divider()
        if tracks.allSatisfy({ model.downloads.mark($0.id) == .done }) {
            Button("Remove Download") { model.downloads.remove(tracks.map(\.id)) }
        } else {
            Button("Download") { model.downloads.add(tracks) }
        }
        Button("Save File to Music Folder") { model.downloads.add(tracks, copyTo: "") }
        if tracks.count == 1, let t = tracks.first {
            Divider()
            if let id = t.album?.id {
                Button("Go to Album") { model.openAlbum(id) }
            }
            ForEach(t.artists.filter { $0.id != nil }, id: \.self) { a in
                Button("Go to \(a.name)") { model.openArtist(a.id!) }
            }
            Divider()
            Button("Copy Link") {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString("https://music.youtube.com/watch?v=\(t.id)", forType: .string)
            }
            Button("Open in Browser") {
                NSWorkspace.shared.open(URL(string: "https://music.youtube.com/watch?v=\(t.id)")!)
            }
        }
    }
}

// MARK: - Cards

/// Cover art is the card: no box around it, just depth and a play button on hover.
struct ItemCard: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let item: Item
    var size: CGFloat = 176
    @State private var hover = false
    @State private var loading = false

    var body: some View {
        VStack(alignment: item.isArtist ? .center : .leading, spacing: 8) {
            ZStack(alignment: .bottomTrailing) {
                ArtworkView(url: thumbnail, size: size, corner: 10, circle: item.isArtist)
                    .shadow(color: .black.opacity(PrefStore.shared.look.dark ? 0.4 : 0.18), radius: 14, y: 8)
                if !item.isArtist && (hover || loading) {
                    Button(action: play) {
                        ZStack {
                            Circle().fill(model.palette.accent.color)
                            if loading {
                                ProgressView().controlSize(.small)
                            } else {
                                Image(systemName: "play.fill").font(.system(size: 15)).foregroundStyle(model.palette.onAccent)
                                    .offset(x: 1)
                            }
                        }
                        .frame(width: 42, height: 42)
                        .shadow(color: .black.opacity(0.35), radius: 8, y: 4)
                    }
                    .buttonStyle(.plain)
                    .padding(10)
                    .transition(.opacity.combined(with: .scale(scale: 0.85)))
                    .help("Play")
                }
            }
            VStack(alignment: item.isArtist ? .center : .leading, spacing: 3) {
                Text(title).font(.system(size: 13, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                Text(subtitle).font(.system(size: 12)).foregroundStyle(.ink2).lineLimit(1)
            }
            .frame(width: size, alignment: item.isArtist ? .center : .leading)
        }
        .contentShape(Rectangle())
        .onTapGesture { open() }
        .modifier(CardLift(on: hover))
        .onHover { h in withAnimation(.easeOut(duration: 0.15)) { hover = h } }
        .contextMenu {
            if let t = item.track { trackMenu([t], player: player, model: model) } else if let id = item.pageId, !item.isArtist { PageMenu(id: id) }
        }
    }

    private func open() {
        if let t = item.track {
            player.startRadio(from: t)
        } else if let r = item.route {
            model.open(r)
        }
    }

    /// Songs play at once; albums and playlists load their tracks first.
    private func play() {
        if let t = item.track { return player.startRadio(from: t) }
        guard let id = item.pageId else { return }
        loading = true
        Task {
            defer { loading = false }
            if let p = try? await model.client.page(id, policy: .preferCache), !p.tracks.isEmpty {
                player.play(tracks: p.tracks)
            }
        }
    }

    private var thumbnail: String? { item.track?.thumbnail ?? item.summary?.thumbnail }
    private var title: String { item.track?.title ?? item.summary?.title ?? "" }
    private var subtitle: String { item.track?.artistLine ?? item.summary?.subtitle ?? "" }
}

struct ShelfHeading: View {
    let title: String
    var body: some View {
        Text(title)
            .font(.display(19, weight: .bold))
            .foregroundStyle(.ink1)
            .padding(.horizontal, pageInset)
    }
}

struct CarouselShelf: View {
    let shelf: Shelf

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if !shelf.title.isEmpty { ShelfHeading(title: shelf.title) }
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 22) {
                    ForEach(shelf.items, id: \.id) { ItemCard(item: $0) }
                }
                .padding(.horizontal, pageInset)
                .padding(.bottom, 14)
            }
            .scrollClipDisabled()
        }
    }
}

/// An album, artist or playlist as a row (filtered search results).
struct SummaryRow: View {
    @Environment(AppModel.self) private var model
    let item: Item
    @State private var hover = false

    var body: some View {
        if let s = item.summary {
            HStack(spacing: 14) {
                ArtworkView(url: s.thumbnail, size: 52, corner: 6, circle: item.isArtist)
                VStack(alignment: .leading, spacing: 3) {
                    Text(s.title).font(.system(size: 13.5, weight: .medium)).foregroundStyle(.ink1).lineLimit(1)
                    Text(s.subtitle).font(.system(size: 12.5)).foregroundStyle(.ink2).lineLimit(1)
                }
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(.ink3).opacity(hover ? 1 : 0)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 8, style: .continuous).fill(.veil(hover ? 0.06 : 0)))
            .contentShape(Rectangle())
            .onTapGesture { if let r = item.route { model.open(r) } }
            .onHover { hover = $0 }
        }
    }
}

/// The core gives up after 10 s, so this always ends.
struct LoadingView: View {
    var body: some View {
        ProgressView().controlSize(.large).frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

struct ErrorView: View {
    let message: String
    var retry: (() -> Void)?

    var body: some View {
        VStack(spacing: 14) {
            Text("Couldn't load this").font(.display(22, weight: .bold)).foregroundStyle(.ink1)
            Text(message).font(.system(size: 13)).foregroundStyle(.ink2).multilineTextAlignment(.center)
                .frame(maxWidth: 380)
            if let retry { Button("Try again", action: retry).buttonStyle(GhostPill()) }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

/// Empty and signed-out states: a statement and, when there is one, the next step.
struct EmptyState<Actions: View>: View {
    let title: String
    let message: String
    @ViewBuilder var actions: Actions

    var body: some View {
        VStack(spacing: 14) {
            Text(title).font(.display(26, weight: .heavy)).foregroundStyle(.ink1).multilineTextAlignment(.center)
            Text(message).font(.system(size: 13.5)).foregroundStyle(.ink2).multilineTextAlignment(.center)
                .frame(maxWidth: 400)
            actions
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(40)
    }
}

extension EmptyState where Actions == EmptyView {
    init(title: String, message: String) {
        self.init(title: title, message: message) { EmptyView() }
    }
}
