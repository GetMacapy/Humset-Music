import CoreBridge
import SwiftUI

struct ContentView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    @Environment(\.openWindow) private var openWindow
    @Environment(\.openSettings) private var openSettings
    @FocusState private var searchFocused: Bool
    /// How far the player has opened out of its bar, and whether it is there at all.
    @State private var opened = 0.0
    @State private var showPlayer = false

    var body: some View {
        @Bindable var model = model
        ZStack {
            NavigationSplitView {
                Sidebar()
                    .navigationSplitViewColumnWidth(min: 200, ideal: 220, max: 280)
            } detail: {
                NavigationStack(path: $model.path) {
                    detailRoot
                        .modifier(PlayerChrome())
                        .navigationDestination(for: Route.self) { route in
                            switch route {
                            case .page(let id):
                                PageView(id: id).modifier(PlayerChrome())
                            }
                        }
                }
                .inspector(isPresented: Binding(get: { model.inspector != nil }, set: { if !$0 { model.inspector = nil } })) {
                    InspectorView()
                        .inspectorColumnWidth(min: 300, ideal: 340, max: 460)
                }
            }
            .searchable(text: $model.query, placement: .toolbar, prompt: "Songs, albums, artists, playlists")
            .searchFocused($searchFocused)
            .onSubmit(of: .search) {
                searchFocused = false
                model.finishSearch()
            }
            .scaleEffect(1 - 0.035 * opened)
            .allowsHitTesting(!model.nowPlayingOpen)
            .accessibilityHidden(model.nowPlayingOpen)

            if showPlayer {
                NowPlayingView(progress: opened).zIndex(1)
            }
        }
        .onChange(of: model.nowPlayingOpen, initial: true) { _, open in
            if open { showPlayer = true }
            // The player has to be laid out once before the cover knows where it is going.
            DispatchQueue.main.async {
                withAnimation(motion(open ? .spring(duration: 0.52, bounce: 0.06) : .spring(duration: 0.42, bounce: 0)) ?? .linear(duration: 0.01)) {
                    opened = open ? 1 : 0
                } completion: {
                    if !model.nowPlayingOpen { showPlayer = false }
                }
            }
        }
        .tint(model.palette.accent.color)
        .containerBackground(for: .window) {
            AmbientBackdrop(url: player.current?.track.thumbnail, palette: model.coverPalette)
        }
        .toolbarBackgroundVisibility(.hidden, for: .windowToolbar)
        .toolbar(model.nowPlayingOpen ? .hidden : .visible, for: .windowToolbar)
        .preferredColorScheme(PrefStore.shared.look.dark ? .dark : .light)
        .sheet(item: $model.asking) { AskingSheet(asking: $0).environment(model) }
        .dropDestination(for: URL.self) { urls, _ in _ = urls.contains { model.openLink($0.absoluteString) } }
        .onChange(of: model.settingsCalls) { openSettings(); NSApp.activate() }
        .task(id: player.current?.track.thumbnail) {
            // The window takes on the colors of whatever is playing.
            guard let url = player.current?.track.thumbnail else { return }
            let p = await Artwork.shared.palette(url)
            withAnimation(motion(.easeInOut(duration: 1.2))) { model.cover = p }
        }
        .onChange(of: model.query) { _, q in
            // A pasted link opens what it points at.
            if q.contains("youtu"), MusicLink.read(q) != nil {
                model.query = ""
                model.openLink(q)
                return
            }
            if !q.isEmpty && model.selection != .search { model.selection = .search }
        }
        .onChange(of: model.selection) { _, s in
            model.path = []
            model.nowPlayingOpen = false
            if s == .search { searchFocused = true }
        }
        .onChange(of: model.showSignIn) { _, show in
            if show { openWindow(id: "signin") }
        }
        .onAppear {
            model.player.onError = { text in model.banner = Banner(kind: .warning, text: text) }
        }
    }

    @ViewBuilder private var detailRoot: some View {
        switch model.selection ?? .home {
        case .search: SearchView()
        case .home: PageView(id: .home)
        case .liked: if model.signedIn { PageView(id: .likedSongs) } else { LikedHere() }
        case .playlists: LibraryGate { PageView(id: .libraryPlaylists) }
        case .albums: LibraryGate { PageView(id: .libraryAlbums) }
        case .history: PageView(id: .history)
        case .downloads: DownloadsView()
        case .local(let id): LocalPlaylistView(id: id).id(id)
        }
    }
}

/// The floating player (and any banner) at the foot of every page.
struct PlayerChrome: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom, spacing: 0) {
            VStack(spacing: 8) {
                if let banner = model.banner { BannerView(banner: banner).transition(.scale(scale: 0.96, anchor: .bottom).combined(with: .opacity)) }
                PlayerBar()
            }
            .animation(motion(.spring(response: 0.35, dampingFraction: 0.8)), value: model.banner)
        }
    }
}

extension View {
    /// For pages with no buttons of their own up there: keeps the search field where it is elsewhere.
    func searchAtTheEnd() -> some View { toolbar(removing: .title).toolbar { ToolbarSpacer(.flexible) } }
}

struct Sidebar: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(spacing: 0) {
            ScrollView(showsIndicators: false) {
                VStack(alignment: .leading, spacing: 2) {
                    SidebarRow(item: .search, title: "Search", icon: "magnifyingglass")
                    SidebarRow(item: .home, title: "Home", icon: "house")
                    heading("Your library")
                    SidebarRow(item: .liked, title: "Liked songs", icon: "heart")
                    SidebarRow(item: .playlists, title: "Playlists", icon: "music.note.list")
                    SidebarRow(item: .albums, title: "Albums", icon: "square.stack")
                    SidebarRow(item: .history, title: "Recently played", icon: "clock")
                    SidebarRow(item: .downloads, title: "Downloads", icon: "arrow.down.circle", working: !model.downloads.queue.isEmpty && model.downloads.hold == nil)
                    HStack {
                        heading("On this Mac")
                        Spacer()
                        Menu {
                            Button("New Playlist…") { model.asking = .newPlaylist([]) }
                            Button("From a YouTube Link…") { model.asking = .fromLink }
                        } label: { Image(systemName: "plus") }
                        .menuStyle(.button).buttonStyle(IconButton(size: 11)).menuIndicator(.hidden).fixedSize()
                        .padding(.top, 12)
                        .help("Add a playlist")
                    }
                    ForEach(model.playlists.all) { p in
                        SidebarRow(item: .local(p.id), title: p.name, icon: "music.note", covers: p.covers) { model.addTo(p.id, $0) }
                            .contextMenu {
                                Button("Play") { model.player.play(tracks: p.tracks) }.disabled(p.tracks.isEmpty)
                                Button("Shuffle") { model.player.shufflePlay(p.tracks) }.disabled(p.tracks.isEmpty)
                                Divider()
                                Button("Rename…") { model.asking = .rename(p) }
                                Button("Download") { model.download(p) }.disabled(p.tracks.isEmpty)
                                Divider()
                                Button("Delete", role: .destructive) { model.deletePlaylist(p.id) }
                            }
                    }
                    if model.playlists.all.isEmpty {
                        SidebarRow(item: nil, title: "New playlist", icon: "plus") { model.asking = .newPlaylist($0) }
                    }
                }
                .padding(.horizontal, 10)
                .padding(.top, 6)
                .padding(.bottom, 12)
            }
            AccountRow().padding(.horizontal, 10).padding(.bottom, 14)
        }
    }

    private func heading(_ t: String) -> some View {
        Text(t).font(.system(size: 11.5, weight: .semibold)).foregroundStyle(.ink3)
            .padding(.leading, 12).padding(.top, 20).padding(.bottom, 6)
    }
}

/// Who is signed in, at the foot of the sidebar.
private struct AccountRow: View {
    @Environment(AppModel.self) private var model
    @State private var hover = false

    var body: some View {
        if model.signedIn {
            Button { model.openSettings(.account) } label: {
                HStack(spacing: 10) {
                    ArtworkView(url: model.account.photo, size: 28, circle: true)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(model.account.name ?? "Signed in").font(.system(size: 13, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                        Text(model.account.expired ? "Sign in again" : model.account.handle ?? "YouTube Music").font(.system(size: 11.5))
                            .foregroundStyle(model.account.expired ? .warn : .ink3).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .padding(.horizontal, 10).padding(.vertical, 7)
                .background(RoundedRectangle(cornerRadius: corner(9), style: .continuous).fill(.veil(hover ? 0.06 : 0)))
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .onHover { hover = $0 }
        } else {
            Button { model.showSignIn = true } label: {
                Label("Sign in for your library", systemImage: "person.crop.circle").frame(maxWidth: .infinity)
            }
            .buttonStyle(GhostPill())
        }
    }
}

private struct SidebarRow: View {
    @Environment(AppModel.self) private var model
    /// Nil for a row that asks for a new playlist.
    let item: SidebarItem?
    let title: String
    let icon: String
    var covers: [String]?
    var working = false
    /// Takes songs dropped on it.
    var drop: (([Track]) -> Void)?
    @State private var hover = false
    @State private var over = false

    var body: some View {
        let on = item != nil && model.selection == item
        Button { if let item { model.path = []; model.nowPlayingOpen = false; model.selection = item } else { drop?([]) } } label: {
            HStack(spacing: 11) {
                if let covers, !covers.isEmpty {
                    MosaicCover(covers: covers, size: 22, radius: 4).padding(.horizontal, -1)
                } else {
                    Image(systemName: icon)
                        .symbolVariant(on ? .fill : .none)
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(on ? model.palette.accent.color : .ink2)
                        .frame(width: 20)
                }
                Text(title)
                    .font(.system(size: 13.5, weight: on ? .semibold : .medium))
                    .foregroundStyle(on ? .ink1 : .ink2)
                    .lineLimit(1)
                Spacer(minLength: 0)
                if working { ProgressRing(value: model.downloads.progress, size: 12) }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(RoundedRectangle(cornerRadius: corner(9), style: .continuous)
                .fill(.veil(over ? 0.2 : on ? 0.12 : hover ? 0.05 : 0)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hover = $0 }
        .modifier(TakesSongs(over: $over, drop: drop))
    }
}

private struct TakesSongs: ViewModifier {
    @Binding var over: Bool
    let drop: (([Track]) -> Void)?
    func body(content: Content) -> some View {
        if let drop {
            content.dropDestination(for: SongDrag.self) { d, _ in
                let t = d.flatMap(\.tracks).map(\.track)
                if !t.isEmpty { drop(t) }
                return !t.isEmpty
            } isTargeted: { over = $0 }
        } else { content }
    }
}

/// Signing in only adds the library and likes; offer it just where it's needed.
struct LibraryGate<Content: View>: View {
    @Environment(AppModel.self) private var model
    @ViewBuilder var content: Content

    var body: some View {
        if model.signedIn {
            content
        } else {
            EmptyState(title: "Your library lives in your account",
                       message: "Sign in to YouTube Music to see your liked songs, playlists and albums. Liking, your own playlists, search and playback work without signing in.") {
                Button("Sign in…") { model.showSignIn = true }
                    .buttonStyle(PrimaryPill(tint: model.palette.accent.color, on: model.palette.onAccent))
                    .padding(.top, 6)
            }
        }
    }
}

struct BannerView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let banner: Banner

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: icon).foregroundStyle(tint)
            Text(banner.text).lineLimit(2).font(.system(size: 12.5)).foregroundStyle(.ink1)
            Spacer()
            if banner.kind == .broken {
                Button("Check for update") { Task { await model.checkHelpers(force: true) } }
                    .buttonStyle(GhostPill())
                if let t = player.current?.track {
                    Button("Open in browser") {
                        NSWorkspace.shared.open(URL(string: "https://music.youtube.com/watch?v=\(t.id)")!)
                    }
                    .buttonStyle(GhostPill())
                }
            }
            if let a = banner.action {
                Button(a) { model.banner = nil; banner.run?() }.buttonStyle(GhostPill())
            }
            Button { model.banner = nil } label: { Image(systemName: "xmark") }
                .buttonStyle(IconButton(size: 11))
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .pane(14, tint: tint.opacity(0.18))
        .frame(maxWidth: 1040)
        .padding(.horizontal, 20)
        .task(id: banner) {
            guard banner.kind != .broken else { return }
            try? await Task.sleep(for: .seconds(banner.kind == .info ? 6 : 10))
            if model.banner == banner { model.banner = nil }
        }
    }

    private var icon: String {
        switch banner.kind {
        case .info: "info.circle"
        case .warning: "exclamationmark.triangle"
        case .broken: "exclamationmark.octagon"
        }
    }

    private var tint: Color {
        switch banner.kind {
        case .info: model.palette.accent.color
        case .warning: .warn
        case .broken: .red
        }
    }
}
