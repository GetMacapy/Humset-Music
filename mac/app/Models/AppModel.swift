import AppKit
import CoreBridge
import Foundation
import Observation

enum SidebarItem: Hashable {
    case search, home, liked, playlists, albums, history, downloads
    /// A playlist kept on this Mac.
    case local(String)
}

enum Route: Hashable {
    case page(PageId)
}

struct Banner: Equatable {
    enum Kind: Equatable { case info, warning, broken }
    let id = UUID()
    var kind: Kind
    var text: String
    var action: String? = nil
    var run: (() -> Void)? = nil

    static func == (a: Banner, b: Banner) -> Bool { a.id == b.id }
}

/// A question the main window asks over everything else.
enum Asking: Identifiable {
    case newPlaylist([Track])
    case rename(LocalPlaylist)
    case fromLink
    var id: String {
        switch self {
        case .newPlaylist: "new"
        case .rename(let p): "rename" + p.id
        case .fromLink: "link"
        }
    }
}

@Observable
final class AppModel {
    let client: CoreClient
    let player: PlayerController
    /// The phone: what it plays, and moving music to and from it.
    let bridge: Bridge
    let likes: Likes
    let playlists: Playlists
    let downloads: Downloads
    let account: AccountInfo
    let net = Net()

    var selection: SidebarItem? = .home
    var asking: Asking?
    /// The page of Settings to show.
    var settingsPage: SettingsPage = .appearance
    /// Goes up to ask for the Settings window.
    var settingsCalls = 0
    var path: [Route] = []
    var query = ""
    var inspector: InspectorTab? = nil
    var banner: Banner?
    var signedIn = false
    var helper: HelperStatus?
    var showSignIn = false
    /// Colors of the current song's cover; the whole window takes them on.
    var cover: Palette = .fallback
    /// Those colors as the theme and accent settings show them.
    var palette: Palette { PrefStore.shared.tint(cover) }
    /// The same for the player, which its cover always lights.
    var coverPalette: Palette { PrefStore.shared.lit(cover) }
    /// Where the player bar and its cover are in the window; the full player opens out of them.
    @ObservationIgnored var barFrame = CGRect.zero
    @ObservationIgnored var barCover = CGRect.zero
    /// The full-window Now Playing view with lyrics.
    var nowPlayingOpen = false
    /// Newest first; synced with the phone.
    var recentSearches: [String] = []
    /// Goes up when the phone changed something here (history, searches, lyrics choices).
    var syncGeneration: UInt64 = 0
    var sync: SyncStatus?
    @ObservationIgnored private var bonjour: NetService?
    @ObservationIgnored private var handoffGeneration: UInt64 = 0
    /// Tile colors by mood, so a mood's page can wear its color.
    var moodColors: [String: UInt32] = [:]

    enum InspectorTab: Hashable { case queue, lyrics }

    init() {
        do {
            client = try CoreClient(dataDir: Places.support, cacheDir: Places.caches,
                                    deviceName: Host.current().localizedName ?? "Mac")
        } catch {
            fatalError("Couldn't open the core: \(error)")
        }
        let session = Places.test == nil ? SessionStore.load() : nil
        if let session { client.setSession(session) }
        likes = Likes(client: client)
        playlists = Playlists()
        downloads = Downloads(client: client, net: net, playlists: playlists)
        account = AccountInfo(client: client)
        player = PlayerController(client: client, likes: likes, net: net)
        bridge = Bridge(client: client, player: player)
        signedIn = session != nil
        selection = switch prefs.startTab { case .home: .home; case .library: .liked; case .search: .search }
        connect()
        player.onBroken = { [weak self] text in
            self?.banner = Banner(kind: .broken, text: text)
        }
        Task { await self.checkHelpers() }
        migrateSearches()
        recentSearches = client.recentSearches()
        if Places.test == nil { startSync() }
        account.refresh()
        likes.catchUp()
        downloads.kick()
        #if HUMSET_TEST
        TestDriver.start(self)
        #endif
    }

    /// Introduces the parts to each other.
    private func connect() {
        likes.say = { [weak self] text, action, run in self?.say(text, action, run) }
        likes.signIn = { [weak self] in self?.showSignIn = true }
        likes.onLike = { [weak self] t in if prefs.downloadLiked { self?.downloads.add([t]) } }
        playlists.onChange = { [weak self] in self?.downloads.followPlaylists() }
        downloads.say = { [weak self] in self?.say($0) }
        downloads.playerIsLoading = { [weak self] in self?.player.status == .loading }
        player.localFile = { [weak self] in self?.downloads.file($0) }
        net.onChange = { [weak self] in
            guard let self else { return }
            self.downloads.networkChanged()
            guard self.net.online else {
                self.player.networkChanged()
                return
            }
            let generation = self.net.generation
            let client = self.client
            Task { [weak self] in
                // Rebuilding the shared HTTP client and its TLS configuration can block.
                await Task.detached(priority: .userInitiated) { client.networkChanged() }.value
                guard let self, self.net.generation == generation else { return }
                self.player.networkChanged()
                self.likes.catchUp()
            }
        }
    }

    /// A short notice above the player, with something to do about it if there is.
    func say(_ text: String, _ action: String? = nil, _ run: (() -> Void)? = nil) {
        banner = Banner(kind: .info, text: text, action: action, run: run)
    }

    func openSettings(_ page: SettingsPage) {
        settingsPage = page
        settingsCalls += 1
    }

    // MARK: - Playlists on this Mac

    func addTo(_ id: String, _ tracks: [Track]) {
        guard let p = playlists[id] else { return }
        let n = playlists.add(tracks, to: id)
        say(n == 0 ? (tracks.count == 1 ? "That song is already in “\(p.name)”." : "Those songs are already in “\(p.name)”.") : "Added \(songs(n)) to “\(p.name)”.")
    }

    func deletePlaylist(_ id: String) {
        guard let (p, at) = playlists.delete(id) else { return }
        if selection == .local(id) { selection = .home }
        say("Deleted “\(p.name)”.", "Undo") { [weak self] in self?.playlists.restore(p, at: at) }
    }

    /// Every song of a page, whether or not it's open.
    func allTracks(_ id: PageId) async throws -> Page { try await client.page(id, policy: .preferCache) }

    // MARK: - Downloads

    func download(_ page: Page) {
        guard let key = page.id.packKey else { return downloads.add(page.tracks) }
        downloads.add(page.tracks, pack: .init(key: key, title: page.title, subtitle: page.subtitle,
                                               thumb: page.thumbnail ?? page.tracks.first?.thumbnail, ids: page.tracks.map(\.id)))
    }

    func download(_ p: LocalPlaylist) {
        downloads.add(p.tracks, pack: .init(key: Downloads.localKey + p.id, title: p.name, subtitle: "Playlist", thumb: p.covers.first, ids: p.tracks.map(\.id)))
    }

    /// Every liked song, for when that setting is turned on.
    func downloadLiked() {
        Task {
            let page = try? await client.page(.likedSongs, policy: .preferCache)
            var seen = Set<String>()
            let all = (likes.unsent + (page?.tracks ?? [])).filter { seen.insert($0.id).inserted }
            guard !all.isEmpty else { return }
            downloads.add(all, pack: .init(key: "liked", title: "Liked songs", subtitle: "Playlist", thumb: all.first?.thumbnail, ids: all.map(\.id)))
        }
    }

    // MARK: - Links

    /// Opens a YouTube link: a page for albums, artists and playlists, or the song itself.
    @discardableResult
    func openLink(_ text: String) -> Bool {
        switch MusicLink.read(text) {
        case nil: return false
        case .page(.likedSongs): selection = .liked
        case .page(let id): nowPlayingOpen = false; open(.page(id))
        case .song(let id):
            Task {
                do {
                    let list = try await client.radio(id)
                    guard !list.isEmpty else { return say("That song couldn't be opened.") }
                    player.play(tracks: list)
                } catch let e as CoreError {
                    if !e.isCancelled { banner = Banner(kind: .warning, text: "Couldn't open the song: \(e.message)") }
                } catch {}
            }
        }
        return true
    }

    func openCopiedLink() {
        guard let t = NSPasteboard.general.string(forType: .string), openLink(t) else {
            return say("Copy a YouTube or YouTube Music link first, then choose this again.")
        }
    }

    // MARK: - Sync with the phone

    /// Listen on the home network and announce it over Bonjour, then watch for what the
    /// phone sends: newer history, searches and lyrics choices, and where it left off.
    private func startSync() {
        do {
            let port = try client.startSyncServer()
            let service = NetService(domain: "local.", type: "_humset._tcp.",
                                     name: Host.current().localizedName ?? "Humset Music", port: Int32(port))
            service.publish()
            bonjour = service
        } catch let e as CoreError {
            banner = Banner(kind: .warning, text: "Phone sync is off: \(e.message)")
        } catch {}
        handoffGeneration = client.syncStatus().handoffGeneration
        Task { [weak self] in
            while let self {
                let s = self.client.syncStatus()
                if s != self.sync { self.sync = s }
                if s.handoffGeneration != self.handoffGeneration {
                    self.handoffGeneration = s.handoffGeneration
                    self.player.adoptHandoff()
                }
                if s.generation != self.syncGeneration {
                    self.syncGeneration = s.generation
                    self.recentSearches = self.client.recentSearches()
                    self.likes.refresh()
                }
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    /// Searches used to live in UserDefaults; move them into the synced store once.
    private func migrateSearches() {
        guard let old = UserDefaults.standard.stringArray(forKey: "recentSearches") else { return }
        for q in old.reversed() { client.rememberSearch(q) }
        UserDefaults.standard.removeObject(forKey: "recentSearches")
    }

    func open(_ route: Route) {
        path.append(route)
    }

    func openAlbum(_ id: String) { open(.page(.album(id: id))) }
    func openArtist(_ id: String) { open(.page(.artist(id: id))) }

    func toggleInspector(_ tab: InspectorTab) {
        if tab == .lyrics {
            nowPlayingOpen.toggle()
            return
        }
        inspector = inspector == tab ? nil : tab
    }

    // MARK: - Search

    /// Remember what's in the search field (once something from it was used).
    func rememberSearch(_ q: String? = nil) {
        let q = (q ?? query).trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else { return }
        client.rememberSearch(q)
        recentSearches = client.recentSearches()
    }

    func forgetSearch(_ q: String) {
        client.forgetSearch(q)
        recentSearches = client.recentSearches()
    }

    func clearRecentSearches() {
        client.clearSearches()
        recentSearches = []
    }

    /// Done typing: keep the search, and let go of the field so keys like Space work again.
    func finishSearch() {
        rememberSearch()
        NSApp.keyWindow?.makeFirstResponder(nil)
    }

    func rememberMoods(_ groups: [MoodGroup]) {
        for g in groups { for m in g.moods { moodColors[m.params] = m.color } }
    }

    // MARK: - Sign-in

    func signedIn(with session: Session) {
        if Places.test == nil { SessionStore.save(session) }
        client.setSession(session)
        signedIn = true
        showSignIn = false
        account.forget()
        account.refresh()
        likes.catchUp()
        Task {
            // Hearts everywhere follow what YouTube has.
            _ = try? await client.page(.likedSongs, policy: .network)
            likes.refresh()
        }
    }

    func signOut() {
        if Places.test == nil { SessionStore.clear() }
        client.setSession(nil)
        signedIn = false
        account.forget()
        likes.refresh()
        if [.playlists, .albums].contains(selection) { selection = .home }
    }

    // MARK: - Helpers (yt-dlp and Deno)

    private static let lastCheckKey = "lastHelperCheck"

    /// Installs missing helpers on first run, and checks for a yt-dlp update once a day.
    func checkHelpers(force: Bool = false) async {
        let status = await client.helperStatus()
        helper = status
        let last = UserDefaults.standard.double(forKey: Self.lastCheckKey)
        let due = Date().timeIntervalSince1970 - last > 24 * 3600
        let missing = status.ytdlpVersion == nil || !status.denoPresent
        guard force || due || missing else { return }
        if missing {
            banner = Banner(kind: .info, text: "Installing the playback helpers (yt-dlp and Deno)…")
        }
        do {
            let s = try await client.updateHelpers()
            helper = s
            UserDefaults.standard.set(Date().timeIntervalSince1970, forKey: Self.lastCheckKey)
            if banner?.kind == .info || (banner?.kind == .broken && s.updated) {
                banner = s.updated ? Banner(kind: .info, text: "Playback helper updated: \(s.message)") : nil
            }
        } catch let e as CoreError {
            if missing {
                banner = Banner(kind: .warning, text: "Couldn't install the playback helpers: \(e.message)")
            }
        } catch {}
    }

    func rollbackHelpers() async {
        do {
            helper = try await client.rollbackHelpers()
            banner = Banner(kind: .info, text: "Went back to the previous yt-dlp.")
        } catch let e as CoreError {
            banner = Banner(kind: .warning, text: e.message)
        } catch {}
    }
}
