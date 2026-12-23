import AVFoundation
import CoreBridge
import Foundation
import Observation
import os

private let log = Logger(subsystem: "local.humset.app", category: "downloads")

/// Songs kept on this Mac for offline, one file each. They are fetched one at a time, after
/// whatever is being played, and the list survives a restart.
@Observable
final class Downloads {
    enum Mark { case waiting, loading, failed, done }

    nonisolated struct Saved: Codable, Equatable {
        var track: TrackData
        var file: String
        var bytes: Int64
        var added: Date
        /// Its copy in the Music folder, if it has one.
        var copy: String?
    }

    /// A song to fetch, and the folder under Music/Humset Music to put a copy in ("" for none of its own).
    nonisolated struct Wanted: Codable, Equatable { var track: TrackData; var copyTo: String? }
    nonisolated struct Failed: Codable, Equatable { var want: Wanted; var reason: String }

    /// An album or playlist downloaded as a whole.
    nonisolated struct Pack: Codable, Equatable, Identifiable {
        var key: String, title: String, subtitle: String
        var thumb: String?
        var ids: [String]
        var id: String { key }
    }

    /// Why the waiting songs aren't moving.
    enum Hold { case paused, costly, offline, retryLater, space
        var text: String {
            switch self {
            case .paused: "Paused"
            case .costly: "Waiting for Wi-Fi: this looks like a phone's hotspot"
            case .offline: "Waiting for a connection"
            case .retryLater: "YouTube asked for a pause. Downloads go on by themselves in a few minutes."
            case .space: "This Mac is almost full. Free some space, then resume."
            }
        }
    }

    nonisolated private struct Index: Codable { var saved: [Saved]; var queue: [Wanted]; var failed: [Failed]; var packs: [Pack]; var paused: Bool }

    static let localKey = "local:"

    private(set) var saved: [String: Saved] = [:]
    private(set) var queue: [Wanted] = []
    private(set) var failed: [Failed] = []
    private(set) var packs: [Pack] = []
    private(set) var hold: Hold?
    private(set) var current: Track?
    /// How much of the song being fetched has arrived, 0 to 1.
    private(set) var progress = 0.0
    /// Songs finished since the list was last empty, for "3 of 24".
    private(set) var finished = 0

    @ObservationIgnored var say: (String) -> Void = { _ in }
    @ObservationIgnored private let client: CoreClient
    @ObservationIgnored private let net: Net
    @ObservationIgnored private let playlists: Playlists
    /// The song someone is waiting to hear goes first.
    @ObservationIgnored var playerIsLoading: () -> Bool = { false }
    @ObservationIgnored private let dir = Places.downloads
    @ObservationIgnored private let index = Places.downloads.appendingPathComponent("index.json")
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var fetching: Task<Void, Never>?
    @ObservationIgnored private var quietUntil = Date.distantPast
    @ObservationIgnored private var trouble = 0
    @ObservationIgnored private var connectionRetries = 0
    @ObservationIgnored private var copied = 0

    init(client: CoreClient, net: Net, playlists: Playlists) {
        self.client = client
        self.net = net
        self.playlists = playlists
        guard let i = index.readJSON(Index.self) else { return }
        saved = Dictionary(i.saved.filter { FileManager.default.fileExists(atPath: dir.appendingPathComponent($0.file).path) }.map { ($0.track.id, $0) },
                           uniquingKeysWith: { a, _ in a })
        queue = i.queue
        failed = i.failed
        packs = i.packs
        if i.paused { hold = .paused }
    }

    // MARK: - What there is

    func mark(_ id: String) -> Mark? {
        if saved[id] != nil { return .done }
        if current?.id == id { return .loading }
        if queue.contains(where: { $0.track.id == id }) { return .waiting }
        return failed.contains { $0.want.track.id == id } ? .failed : nil
    }

    func file(_ id: String) -> URL? {
        guard let s = saved[id] else { return nil }
        let u = dir.appendingPathComponent(s.file)
        return FileManager.default.fileExists(atPath: u.path) ? u : nil
    }

    var newestFirst: [Track] { saved.values.sorted { $0.added > $1.added }.map(\.track.track) }
    var bytes: Int64 { saved.values.reduce(0) { $0 + $1.bytes } }
    func pack(_ key: String) -> Pack? { packs.first { $0.key == key } }

    func tracks(_ p: Pack) -> [Track] {
        let waiting = Dictionary((queue + failed.map(\.want)).map { ($0.track.id, $0.track) }, uniquingKeysWith: { a, _ in a })
        return p.ids.compactMap { (saved[$0]?.track ?? waiting[$0])?.track }
    }

    // MARK: - Asking for songs

    func add(_ tracks: [Track], pack: Pack? = nil, copyTo: String? = nil) {
        if let pack { packs.removeAll { $0.key == pack.key }; packs.insert(pack, at: 0) }
        if queue.isEmpty { finished = 0 }
        var seen = Set<String>()
        for t in tracks where !t.unavailable && seen.insert(t.id).inserted {
            if let i = queue.firstIndex(where: { $0.track.id == t.id }) {
                if let copyTo { queue[i].copyTo = copyTo }
            } else if saved[t.id] == nil || copyTo != nil {
                queue.append(Wanted(track: TrackData(t), copyTo: copyTo))
            }
        }
        failed.removeAll { seen.contains($0.want.track.id) }
        if hold == .paused || hold == .space { hold = nil }
        save()
        kick()
    }

    func pause() {
        hold = .paused
        fetching?.cancel()
        save()
    }

    func resume() {
        hold = nil
        trouble = 0
        kick()
    }

    func cancel(_ ids: some Collection<String>) {
        let gone = Set(ids)
        queue.removeAll { gone.contains($0.track.id) }
        failed.removeAll { gone.contains($0.want.track.id) }
        if let c = current, gone.contains(c.id) { fetching?.cancel() }
        tidyPacks()
        if queue.isEmpty { hold = nil }
        save()
    }

    func retry() {
        queue += failed.map(\.want)
        failed = []
        save()
        resume()
    }

    /// Delete the songs from the app. A copy in the Music folder stays.
    func remove(_ ids: some Collection<String>) {
        for id in ids {
            guard let s = saved.removeValue(forKey: id) else { continue }
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(s.file))
        }
        tidyPacks()
        save()
    }

    /// Delete an album's songs, except those another downloaded album or playlist also has.
    func removePack(_ key: String) {
        guard let p = pack(key) else { return }
        packs.removeAll { $0.key == key }
        let elsewhere = Set(packs.flatMap(\.ids))
        let ids = p.ids.filter { !elsewhere.contains($0) }
        cancel(ids)
        remove(ids)
    }

    private func tidyPacks() { packs.removeAll { p in !p.ids.contains { mark($0) != nil } } }

    /// A downloaded playlist stays complete: songs added to it later come down by themselves.
    func followPlaylists() {
        for p in packs where p.key.hasPrefix(Self.localKey) {
            guard let now = playlists[String(p.key.dropFirst(Self.localKey.count))] else {
                packs.removeAll { $0.key == p.key }
                continue
            }
            let next = Pack(key: p.key, title: now.name, subtitle: "Playlist", thumb: now.covers.first, ids: now.tracks.map(\.id))
            guard next != p, let i = packs.firstIndex(where: { $0.key == p.key }) else { continue }
            packs[i] = next
            let fresh = now.tracks.filter { !p.ids.contains($0.id) }
            if !fresh.isEmpty { add(fresh) }
        }
        save()
    }

    // MARK: - Fetching

    /// A new route may allow downloading.
    func networkChanged() {
        connectionRetries = 0
        if (!net.online || net.costly && prefs.downloadOnWifi), let id = current?.id, saved[id] == nil {
            fetching?.cancel()
        }
        guard net.online else { return }
        quietUntil = .distantPast
        if hold == .offline || hold == .costly || hold == .retryLater { hold = nil }
        kick()
    }

    /// Carry on with what's waiting, if anything is.
    func kick() {
        guard worker == nil, !queue.isEmpty else { return }
        worker = Task { [weak self] in
            await self?.work()
            self?.worker = nil
        }
    }

    private var blocked: Hold? {
        if hold == .paused || hold == .space { return hold }
        if quietUntil > .now { return .retryLater }
        if !net.online { return .offline }
        if net.costly, prefs.downloadOnWifi { return .costly }
        let free = (try? dir.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage
        if let free, free < 500 * 1024 * 1024 { return .space }
        return nil
    }

    private func work() async {
        while let w = queue.first {
            if saved[w.track.id] == nil, let why = blocked {
                hold = why
                if why == .retryLater {
                    let wait = quietUntil.timeIntervalSinceNow
                    Task { [weak self] in
                        try? await Task.sleep(for: .seconds(max(1, wait) + 1))
                        if self?.hold == .retryLater { self?.hold = nil; self?.kick() }
                    }
                }
                return
            }
            hold = nil
            let job = Task { await fetch(w) }
            fetching = job
            await job.value
            fetching = nil
            current = nil
        }
        if copied > 0 { say("Saved \(songs(copied)) to Music › Humset Music.") }
        copied = 0
    }

    private func fetch(_ w: Wanted) async {
        let id = w.track.id
        let route = net.generation
        progress = 0
        current = w.track.track
        do {
            if saved[id] == nil {
                let (file, bytes) = try await obtain(w.track.track)
                saved[id] = Saved(track: w.track, file: file, bytes: bytes, added: .now)
                if let url = w.track.thumb { await Artwork.shared.keep(url) }
            }
            trouble = 0
            connectionRetries = 0
            if let folder = queue.first(where: { $0.track.id == id })?.copyTo ?? w.copyTo, let s = saved[id] {
                saved[id]?.copy = try await Self.copyOut(s, from: dir.appendingPathComponent(s.file), folder: folder)
                copied += 1
            }
            queue.removeAll { $0.track.id == id }
            finished += 1
            save()
        } catch {
            // Paused, or taken off the list: nothing went wrong.
            if Task.isCancelled || (error as? CoreError)?.isCancelled == true || (error as? URLError)?.code == .cancelled { return }
            let core = error as? CoreError
            log.warning("download failed: \(core?.message ?? error.localizedDescription, privacy: .public)")
            if core?.needsVerification == true { return quiet(for: Double(client.refusedFor()) + 1) }
            if case .RateLimited(let seconds)? = core { return quiet(for: Double(seconds)) }
            if !net.online { return }
            if route != net.generation { return }
            if connectionRetries < 3, core?.isTransientConnectionError == true || Net.isConnectionError(error) {
                connectionRetries += 1
                try? await Task.sleep(for: .seconds(1 << connectionRetries))
                return
            }
            connectionRetries = 0
            failed.append(Failed(want: w, reason: core?.message ?? error.localizedDescription))
            queue.removeAll { $0.track.id == id }
            save()
            // Several in a row is not about the songs: leave YouTube alone for a while.
            trouble += 1
            if trouble >= 4 { trouble = 0; quiet() }
        }
    }

    private func quiet(for seconds: TimeInterval = 12 * 60) {
        quietUntil = Date(timeIntervalSinceNow: max(seconds, 1))
    }

    private func obtain(_ track: Track) async throws -> (String, Int64) {
        while playerIsLoading() { try await Task.sleep(for: .milliseconds(300)) }
        let id = track.id
        let recording = try await client.audioRecording(track, online: net.online)
        let low = prefs.downloadQuality == .saver
        let part = dir.appendingPathComponent("\(id).part")
        let tell: @MainActor @Sendable (Double) -> Void = { [weak self] p in if self?.current?.id == id { self?.progress = p } }
        do {
            try await Self.pull(try await client.stream(recording, low: low, refresh: false), to: part, progress: tell)
        } catch is Refused {
            try await Self.pull(try await client.stream(recording, low: low, refresh: true), to: part, progress: tell)
        }
        let name = "\(id).m4a"
        let done = dir.appendingPathComponent(name)
        try? FileManager.default.removeItem(at: done)
        try FileManager.default.moveItem(at: part, to: done)
        try await Task.sleep(for: .milliseconds(600))
        let size = (try? done.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        return (name, Int64(size))
    }

    nonisolated private struct Refused: LocalizedError {
        let status: Int
        var errorDescription: String? { "YouTube answered with an error (\(status))." }
    }
    nonisolated private struct CutShort: LocalizedError { var errorDescription: String? { "The download stopped early." } }

    /// YouTube hands a file over quickly in pieces, and slowly in one go.
    @concurrent nonisolated private static func pull(_ s: AudioStream, to part: URL, progress: @escaping @MainActor @Sendable (Double) -> Void) async throws {
        guard let url = URL(string: s.url) else { throw CutShort() }
        FileManager.default.createFile(atPath: part.path, contents: nil)
        let out = try FileHandle(forWritingTo: part)
        defer { try? out.close() }
        var total = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "clen" }?.value.flatMap(Int64.init)
        var at: Int64 = 0
        let piece: Int64 = 1024 * 1024
        while total == nil || at < total! {
            try Task.checkCancellation()
            var r = URLRequest(url: url, timeoutInterval: 20)
            for h in s.httpHeaders { r.setValue(h.value, forHTTPHeaderField: h.name) }
            r.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            r.setValue("bytes=\(at)-\(min(at + piece, total ?? .max) - 1)", forHTTPHeaderField: "Range")
            let (data, resp) = try await URLSession.shared.data(for: r)
            guard let http = resp as? HTTPURLResponse else { throw CutShort() }
            if http.statusCode == 416, total == nil { break }
            guard http.statusCode == 206 || http.statusCode == 200 else { throw Refused(status: http.statusCode) }
            guard !data.isEmpty else { throw CutShort() }
            if http.statusCode == 200 { try out.truncate(atOffset: 0); at = 0; total = Int64(data.count) }
            if let n = http.value(forHTTPHeaderField: "Content-Range")?.split(separator: "/").last.flatMap({ Int64($0) }) { total = n }
            try out.write(contentsOf: data)
            at += Int64(data.count)
            let part = total.map { Double(at) / Double($0) } ?? 0
            await progress(min(part, 1))
        }
        guard at > 0 else { throw CutShort() }
    }

    // MARK: - Copies for other apps

    /// An ordinary file with its title, artist and cover, in the Music folder.
    @concurrent nonisolated private static func copyOut(_ s: Saved, from: URL, folder: String) async throws -> String {
        let t = s.track.track
        if let old = s.copy, FileManager.default.fileExists(atPath: old) { return old }
        let dir = folder.isEmpty ? Places.music : Places.music.appendingPathComponent(plain(folder), isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let to = dir.appendingPathComponent(plain("\(t.title) - \(t.artistLine)") + ".m4a")
        if FileManager.default.fileExists(atPath: to.path) { return to.path }

        let asset = AVURLAsset(url: from)
        guard let export = AVAssetExportSession(asset: asset, presetName: AVAssetExportPresetPassthrough) else { throw CutShort() }
        func item(_ id: AVMetadataIdentifier, _ v: any NSCopying & NSObjectProtocol) -> AVMetadataItem {
            let m = AVMutableMetadataItem()
            m.identifier = id
            m.value = v
            m.extendedLanguageTag = "und"
            return m
        }
        var tags = [item(.commonIdentifierTitle, t.title as NSString), item(.commonIdentifierArtist, t.artistLine as NSString)]
        if let a = t.album?.name { tags.append(item(.commonIdentifierAlbumName, a as NSString)) }
        if let url = t.thumbnail, let jpg = await Artwork.shared.jpeg(url) {
            let m = AVMutableMetadataItem()
            m.identifier = .commonIdentifierArtwork
            m.value = jpg as NSData
            m.dataType = kCMMetadataBaseDataType_JPEG as String
            tags.append(m)
        }
        export.metadata = tags
        // Some files claim twice their length, with nothing in the second half.
        if let secs = t.durationSecs, secs > 10 {
            let d = try await asset.load(.duration).seconds
            if (1.9...2.1).contains(d / Double(secs)) { export.timeRange = CMTimeRange(start: .zero, duration: CMTime(seconds: d / 2, preferredTimescale: 600)) }
        }
        let tmp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".m4a")
        defer { try? FileManager.default.removeItem(at: tmp) }
        try await export.export(to: tmp, as: .m4a)
        try FileManager.default.moveItem(at: tmp, to: to)
        return to.path
    }

    /// A name every disk accepts.
    nonisolated static func plain(_ s: String) -> String {
        let bad = CharacterSet(charactersIn: "/\\:*?\"<>|").union(.controlCharacters)
        let t = s.components(separatedBy: bad).joined(separator: " ").trimmingCharacters(in: CharacterSet(charactersIn: " ."))
        return t.isEmpty ? "Untitled" : String(t.prefix(120))
    }

    private func save() {
        index.writeJSON(Index(saved: Array(saved.values), queue: queue, failed: failed, packs: packs, paused: hold == .paused))
    }
}

private extension CoreError {
    var isTransientConnectionError: Bool {
        switch self {
        case .Offline, .Timeout: true
        default: false
        }
    }
}

extension PageId {
    /// What a page is called among the downloads, or nil if it isn't something to download whole.
    var packKey: String? {
        switch self {
        case .album(let id): "album:\(id)"
        case .playlist(let id): "playlist:\(id)"
        case .likedSongs: "liked"
        default: nil
        }
    }
}
