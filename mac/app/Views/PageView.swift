import CoreBridge
import SwiftUI

/// Any browsable page. Shows the stored copy at once, then refreshes it if stale.
struct PageView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let id: PageId

    @State private var page: Page?
    @State private var error: String?
    @State private var refreshing = false
    @State private var raw: Palette?
    @State private var recent: [Track] = []
    private var tint: Palette? { raw.map { PrefStore.shared.lit($0) } }

    var body: some View {
        Group {
            if let page {
                content(page)
            } else if let error {
                ErrorView(message: error) { Task { await load(force: true) } }
            } else {
                LoadingView()
            }
        }
        .toolbar(removing: .title)
        .toolbar {
            ToolbarItem {
                Button { Task { await load(force: true) } } label: {
                    if refreshing { ProgressView().controlSize(.small) } else { Label("Refresh", systemImage: "arrow.clockwise") }
                }
                .keyboardShortcut("r", modifiers: .command)
                .help("Refresh (⌘R)")
            }
        }
        .task(id: id) { await load(force: false) }
        .task(id: "\(player.current?.uid ?? 0)\(model.syncGeneration)") {
            guard id == .home, prefs.showRecent else { return }
            var seen = Set<String>()
            recent = ((try? await model.client.page(.history, policy: .preferCache))?.tracks ?? []).filter { seen.insert($0.id).inserted }
        }
        .task(id: page?.thumbnail) {
            guard let url = page?.thumbnail else { return }
            let p = await Artwork.shared.palette(url)
            withAnimation(motion(.easeOut(duration: 0.6))) { raw = p }
        }
        .onChange(of: player.current?.uid) { _, _ in
            if id == .history { Task { await load(force: true) } }
        }
        .onChange(of: model.net.generation) { _, _ in
            // A page that failed on the old network gets another go.
            if error != nil { Task { await load(force: true) } }
        }
        .onChange(of: model.syncGeneration) { _, _ in
            if id == .history { Task { await load(force: true) } }
        }
    }

    private var fallbackTitle: String {
        switch id {
        case .home: "Home"
        case .likedSongs: "Liked songs"
        case .libraryPlaylists: "Your playlists"
        case .libraryAlbums: "Your albums"
        case .history: "Recently played"
        case .category(_, let title): title
        default: ""
        }
    }

    private func load(force: Bool) async {
        if !force, page == nil, let cached = try? await model.client.page(id, policy: .cacheOnly) {
            page = cached
            if !cached.stale { return }
        }
        refreshing = true
        defer { refreshing = false }
        do {
            let p = try await model.client.page(id, policy: force || page != nil ? .network : .preferCache)
            page = p
            if id == .likedSongs { model.likes.refresh() }
            error = nil
        } catch let e as CoreError {
            if e.isCancelled { return }
            if case .SignedOut = e { model.account.expired = true }
            if page == nil { error = e.message } else { model.banner = Banner(kind: .warning, text: e.message) }
        } catch {
            if page == nil { self.error = error.localizedDescription }
        }
    }

    /// Likes made here that YouTube hasn't taken yet belong at the top of Liked songs.
    private func whole(_ p: Page) -> Page {
        guard id == .likedSongs, !model.likes.unsent.isEmpty else { return p }
        var q = p
        let have = Set(p.tracks.map(\.id))
        q.tracks = model.likes.unsent.filter { !have.contains($0.id) } + p.tracks
        return q
    }

    @ViewBuilder
    private func content(_ page: Page) -> some View {
        let p = whole(page)
        let kind = Kind(id)
        ScrollView {
            VStack(alignment: .leading, spacing: 34) {
                switch kind {
                case .artist: ArtistHero(page: p)
                case .collection: CollectionHero(page: p, numbered: { if case .album = id { true } else { false } }())
                case .feed, .list: SimpleHeader(title: p.title.isEmpty ? fallbackTitle : p.title,
                                                subtitle: kind == .list ? p.subtitle : nil,
                                                offline: p.offline, tracks: kind == .list ? p.tracks : [])
                }

                if id == .home, prefs.showRecent, recent.count > 2 {
                    CarouselShelf(shelf: Shelf(title: "Recently played", style: .carousel, items: recent.prefix(16).map { .song(track: $0) }))
                }

                if !p.tracks.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        if kind == .artist { ShelfHeading(title: "Top songs") }
                        let album: Bool = if case .album = id { true } else { false }
                        TrackList(tracks: p.tracks, numbered: true, showArtwork: !album,
                                  showAlbum: !album && kind != .artist) { i in
                            player.play(tracks: p.tracks, startAt: i)
                        }
                        .padding(.horizontal, pageInset - 12)
                    }
                }

                if p.tracks.isEmpty && p.shelves.isEmpty {
                    EmptyState(title: id == .history ? "Nothing played yet" : "Nothing here yet",
                               message: id == .history ? "Songs you play on this Mac show up here." : "This page has no songs or albums.")
                        .frame(height: 260)
                }

                ForEach(Array(p.shelves.enumerated()), id: \.offset) { _, s in
                    if !(kind == .artist && s.style == .list) && !s.items.isEmpty {
                        CarouselShelf(shelf: s)
                    }
                }

                if p.skipped > 0 {
                    Text("\(p.skipped) item\(p.skipped == 1 ? "" : "s") on this page couldn't be read.")
                        .font(.system(size: 11.5)).foregroundStyle(.ink3)
                        .padding(.horizontal, pageInset)
                }
            }
            .padding(.bottom, 28)
        }
        .scrollContentBackground(.hidden)
        .background(alignment: .top) {
            // A mood's page wears its tile's color.
            if case .category(let params, _) = id, let c = model.moodColors[params] {
                LinearGradient(colors: [Palette.RGB(hex: c & 0xFFFFFF).color.opacity(0.5), .clear],
                               startPoint: .top, endPoint: .bottom)
                    .frame(height: 420)
                    .ignoresSafeArea()
                    .allowsHitTesting(false)
            }
            // The page's own cover washes down from the top.
            if let tint, kind != .feed {
                LinearGradient(colors: [tint.accent.color.opacity(0.28), tint.base.color.opacity(0.2), .clear],
                               startPoint: .top, endPoint: .bottom)
                    .frame(height: 520)
                    .ignoresSafeArea()
                    .allowsHitTesting(false)
            }
        }
    }

    enum Kind: Equatable {
        case artist, collection, feed, list
        init(_ id: PageId) {
            switch id {
            case .artist: self = .artist
            case .album, .playlist, .likedSongs: self = .collection
            case .home, .libraryPlaylists, .libraryAlbums, .category: self = .feed
            case .history: self = .list
            }
        }
    }
}

/// Albums, playlists and liked songs: cover on the left, a poster title beside it.
struct CollectionHero: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let page: Page
    let numbered: Bool
    @State private var expanded = false

    var body: some View {
        HStack(alignment: .bottom, spacing: 28) {
            ArtworkView(url: page.thumbnail, size: 232, corner: 12)
                .shadow(color: .black.opacity(0.5), radius: 30, y: 18)
            VStack(alignment: .leading, spacing: 10) {
                if !page.subtitle.isEmpty {
                    Text(page.subtitle).font(.system(size: 13, weight: .medium)).foregroundStyle(.ink2).lineLimit(2)
                }
                Text(page.title)
                    .font(.display(48))
                    .foregroundStyle(.ink1)
                    .lineLimit(2)
                    .minimumScaleFactor(0.5)
                    .fixedSize(horizontal: false, vertical: true)
                if let d = page.description, !d.isEmpty {
                    Text(d).font(.system(size: 13)).foregroundStyle(.ink2)
                        .lineLimit(expanded ? nil : 2)
                        .frame(maxWidth: 560, alignment: .leading)
                        .onTapGesture { withAnimation { expanded.toggle() } }
                }
                PlayRow(page: page).padding(.top, 8)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, pageInset)
        .padding(.top, 28)
    }
}

/// Artist pages open on a wide banner with the name set large across it.
struct ArtistHero: View {
    let page: Page
    @Environment(\.displayScale) private var scale
    @State private var banner: NSImage?

    var body: some View {
        ZStack(alignment: .bottomLeading) {
            GeometryReader { geo in
                if let banner {
                    Image(nsImage: banner)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .frame(width: geo.size.width, height: geo.size.height, alignment: .top)
                        .clipped()
                        .mask(LinearGradient(colors: [.black, .black, .clear], startPoint: .top, endPoint: .bottom))
                        .transition(.opacity)
                }
            }
            .frame(height: 380)

            VStack(alignment: .leading, spacing: 12) {
                Text(page.title)
                    .font(.display(68, weight: .black))
                    .foregroundStyle(.ink1)
                    .lineLimit(1)
                    .minimumScaleFactor(0.4)
                    .shadow(color: .black.opacity(0.35), radius: 20, y: 4)
                if !page.subtitle.isEmpty {
                    Text(page.subtitle).font(.system(size: 13, weight: .medium)).foregroundStyle(.ink2)
                }
                PlayRow(page: page).padding(.top, 6)
            }
            .padding(.horizontal, pageInset)
            .padding(.bottom, 4)
        }
        .task(id: page.thumbnail) {
            guard let url = page.thumbnail else { return }
            let img = await Artwork.shared.image(url, pixels: Int(1400 * scale))
            withAnimation(.easeOut(duration: 0.4)) { banner = img }
        }
    }
}

/// Home, your library and history: a plain large title.
struct SimpleHeader: View {
    @Environment(PlayerController.self) private var player
    let title: String
    var subtitle: String?
    var offline = false
    var tracks: [Track] = []

    var body: some View {
        HStack(alignment: .lastTextBaseline) {
            VStack(alignment: .leading, spacing: 6) {
                Text(title).font(.display(40)).foregroundStyle(.ink1)
                if let subtitle, !subtitle.isEmpty {
                    Text(subtitle).font(.system(size: 13)).foregroundStyle(.ink2)
                }
            }
            Spacer()
            if offline {
                Label("Offline: showing your saved copy", systemImage: "wifi.slash")
                    .font(.system(size: 12)).foregroundStyle(.ink2)
            }
            if !tracks.isEmpty {
                Button { player.play(tracks: tracks) } label: { Label("Play all", systemImage: "play.fill") }
                    .buttonStyle(GhostPill())
            }
        }
        .padding(.horizontal, pageInset)
        .padding(.top, 28)
    }
}

struct PlayRow: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let page: Page

    var body: some View {
        HStack(spacing: 10) {
            Button { player.play(tracks: page.tracks) } label: {
                Label("Play", systemImage: "play.fill")
            }
            .buttonStyle(PrimaryPill(tint: model.palette.accent.color, on: model.palette.onAccent))
            Button { player.shufflePlay(page.tracks) } label: {
                Label("Shuffle", systemImage: "shuffle")
            }
            .buttonStyle(GhostPill())
            if let first = page.tracks.first {
                Button { player.startRadio(from: first) } label: {
                    Label("Radio", systemImage: "dot.radiowaves.left.and.right")
                }
                .buttonStyle(GhostPill())
            }
            if let key = page.id.packKey {
                DownloadPill(key: key, tracks: page.tracks) { model.download(page) }
                Menu {
                    Button("Play Next") { player.playNext(page.tracks) }
                    Button("Add to Queue") { player.addToQueue(page.tracks) }
                    Divider()
                    Button("Save to My Playlists") {
                        let id = model.playlists.create(page.title, page.tracks)
                        model.say("Saved “\(page.title)” with \(songs(page.tracks.count)).", "Show") { model.selection = .local(id) }
                    }
                    AddToMenu(tracks: page.tracks, model: model)
                    Button("Save Files to Music Folder") { model.downloads.add(page.tracks, copyTo: page.title) }
                    if let link {
                        Divider()
                        Button("Copy Link") { NSPasteboard.general.clearContents(); NSPasteboard.general.setString(link, forType: .string) }
                    }
                } label: { Image(systemName: "ellipsis").frame(height: 16) }
                .menuStyle(.button).buttonStyle(GhostPill()).menuIndicator(.hidden).fixedSize()
            }
            if page.offline {
                Label("Offline: saved copy", systemImage: "wifi.slash")
                    .font(.system(size: 12)).foregroundStyle(.ink2).padding(.leading, 6)
            }
        }
        .disabled(page.tracks.isEmpty)
    }

    private var link: String? {
        switch page.id {
        case .playlist(let id): "https://music.youtube.com/playlist?list=\(id)"
        case .album(let id): "https://music.youtube.com/browse/\(id)"
        default: nil
        }
    }
}

extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}
