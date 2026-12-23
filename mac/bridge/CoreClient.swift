// The one actor that wraps the generated UniFFI bindings.
//
// UniFFI does not pass Swift task cancellation to Rust, so every request gets an
// id, and cancelling the Swift task calls `cancel(req:)` on the core.

import Foundation
import Synchronization

public actor CoreClient {
    public nonisolated let core: Core
    private nonisolated let ids = Atomic<UInt64>(1)

    public init(dataDir: URL, cacheDir: URL, deviceName: String) throws {
        core = try Core(config: CoreConfig(dataDir: dataDir.path, cacheDir: cacheDir.path, deviceName: deviceName),
                        resolver: nil)
    }

    private nonisolated func nextId() -> UInt64 {
        ids.add(1, ordering: .relaxed).newValue
    }

    /// Runs a core call; cancelling the calling task cancels the Rust work too.
    private nonisolated func call<T: Sendable>(_ body: @Sendable (UInt64) async throws -> T) async throws -> T {
        let req = nextId()
        let core = self.core
        return try await withTaskCancellationHandler {
            try await body(req)
        } onCancel: {
            core.cancel(req: req)
        }
    }

    // MARK: - Async calls

    public nonisolated func search(_ query: String, filter: SearchFilter) async throws -> SearchPage {
        try await call { try await self.core.search(req: $0, query: query, filter: filter) }
    }

    public nonisolated func page(_ id: PageId, policy: CachePolicy) async throws -> Page {
        try await call { try await self.core.page(req: $0, id: id, policy: policy) }
    }

    public nonisolated func stream(_ trackId: String, refresh: Bool = false) async throws -> AudioStream {
        try await call { try await self.core.stream(req: $0, track: trackId, refresh: refresh) }
    }

    public nonisolated func audioRecording(_ track: Track, online: Bool) async throws -> String {
        try await call { try await self.core.audioRecording(req: $0, track: track, online: online) }
    }

    /// A link in a chosen quality, for a download.
    public nonisolated func stream(_ trackId: String, low: Bool, refresh: Bool) async throws -> AudioStream {
        try await call { try await self.core.streamAs(req: $0, track: trackId, low: low, refresh: refresh) }
    }

    public nonisolated func account() async throws -> Account {
        try await call { try await self.core.account(req: $0) }
    }

    public nonisolated func lyrics(_ trackId: String) async throws -> Lyrics? {
        try await call { try await self.core.lyrics(req: $0, track: trackId) }
    }

    public nonisolated func suggest(_ query: String) async throws -> Suggestions {
        try await call { try await core.suggest(req: $0, query: query) }
    }

    public nonisolated func moods() async throws -> [MoodGroup] {
        try await call { try await core.moods(req: $0) }
    }

    public nonisolated func lyricsVersions(_ trackId: String, query: String? = nil) async throws -> [LyricsVersion] {
        try await call { try await core.lyricsVersions(req: $0, track: trackId, query: query) }
    }

    public nonisolated func radio(_ trackId: String) async throws -> [Track] {
        try await call { try await self.core.radio(req: $0, track: trackId) }
    }

    public nonisolated func setLiked(_ trackId: String, liked: Bool) async throws {
        try await core.setLiked(track: trackId, liked: liked)
    }

    public nonisolated func helperStatus() async -> HelperStatus {
        await core.helperStatus()
    }

    public nonisolated func updateHelpers() async throws -> HelperStatus {
        try await core.updateHelpers()
    }

    public nonisolated func rollbackHelpers() async throws -> HelperStatus {
        try await core.rollbackHelpers()
    }

    // MARK: - Quick synchronous calls

    public nonisolated func queue() -> QueueSnapshot { core.queue() }
    public nonisolated func apply(_ action: QueueAction) -> QueueSnapshot { core.queueApply(action: action) }
    public nonisolated func prepare(_ ids: [String]) { core.prepare(tracks: ids) }
    /// Another network, or a VPN came or went: fresh connections, fresh links.
    public nonisolated func networkChanged() { core.networkChanged() }
    /// Seconds left in the audio lookup cooldown.
    public nonisolated func refusedFor() -> UInt64 { core.refusedFor() }
    public nonisolated func cachedStream(_ id: String) -> AudioStream? { core.cachedStream(trackId: id) }
    public nonisolated func cachedAudioRecording(_ id: String) -> String? { core.cachedAudioRecording(trackId: id) }
    public nonisolated func recordPlay(_ track: Track) { core.recordPlay(track: track) }
    public nonisolated func likedIds() -> [String] { core.likedIds() }
    /// Listen in the smallest audio there is, to save data.
    public nonisolated func setSaver(_ on: Bool) { core.setSaver(on: on) }
    public nonisolated func isLiked(_ id: String) -> Bool { core.isLiked(trackId: id) }
    public nonisolated func setLyrics(_ id: String, _ l: Lyrics?) throws { try core.setLyrics(track: id, lyrics: l) }
    public nonisolated func lyricsPinned(_ id: String) -> Bool { core.lyricsPinned(track: id) }
    public nonisolated func importLyrics(_ id: String, text: String, name: String) throws -> Lyrics {
        try core.importLyrics(track: id, text: text, name: name)
    }
    // Sync with the phone
    public nonisolated func notePlayback(_ position: Double, playing: Bool) {
        core.notePlayback(positionSecs: position, playing: playing)
    }
    public nonisolated func handoff() -> Handoff? { core.handoff() }
    public nonisolated func syncStatus() -> SyncStatus { core.syncStatus() }
    // The live link with the phone
    public nonisolated func listen(_ l: LinkListener) { core.setLinkListener(listener: l) }
    public nonisolated func publish(_ s: LinkState) { core.linkPublish(state: s) }
    public nonisolated func command(_ c: LinkCommand, to id: String) -> Bool { core.linkCommand(to: id, command: c) }
    public nonisolated func ask(_ id: String) -> Bool { core.linkAsk(from: id) }
    public nonisolated func handOver(to id: String, position: Double, running: Bool) throws {
        try core.linkHandOver(to: id, positionSecs: position, running: running)
    }
    public nonisolated func startSyncServer() throws -> UInt16 { try core.startSyncServer() }
    public nonisolated func pairingCode() -> PairingCode { core.pairingCode() }
    public nonisolated func pairedDevices() -> [PairedDevice] { core.pairedDevices() }
    public nonisolated func unpairAll() { core.unpairAll() }
    public nonisolated func setShareAccount(_ on: Bool) { core.setShareAccount(on: on) }
    public nonisolated func recentSearches() -> [String] { core.recentSearches() }
    public nonisolated func rememberSearch(_ q: String) { core.rememberSearch(query: q) }
    public nonisolated func forgetSearch(_ q: String) { core.forgetSearch(query: q) }
    public nonisolated func clearSearches() { core.clearSearches() }
    public nonisolated func setSession(_ s: Session?) { core.setSession(session: s) }
    public nonisolated var signedIn: Bool { core.signedIn() }
}

extension CoreError {
    /// A short sentence for the interface.
    public var message: String {
        switch self {
        case .Offline: "Couldn't reach YouTube. Check your connection."
        case .Timeout: "YouTube didn't answer in time."
        case .RateLimited(let s): "YouTube is limiting playback requests. Try again in \(waitText(s))."
        case .Http(let status): "YouTube answered with an error (\(status))."
        case .Parse: "YouTube changed its page format; showing what could be read."
        case .NotFound: "Not found."
        case .NotCached: "Not saved yet."
        case .Unavailable(let reason): reason
        case .Cancelled: "Cancelled."
        case .Helper(let message):
            needsVerification ? "YouTube wants to check you're a person. Try again in a few minutes." : "Playback helper: \(message)"
        case .SignedOut: "Sign in to see your library."
        case .Storage(let message): "Storage problem: \(message)"
        case .Internal(let message): message
        case .Sync(let message): message
        }
    }

    public var isCancelled: Bool {
        if case .Cancelled = self { return true }
        return false
    }

    public var needsVerification: Bool {
        if case .Helper(let detail) = self { return detail.localizedCaseInsensitiveContains("not a bot") }
        return false
    }
}

extension Track {
    public var artistLine: String { artists.map(\.name).joined(separator: ", ") }
}

/// "40 s" or "3 min".
public func waitText(_ secs: UInt64) -> String { secs < 90 ? "\(max(secs, 1)) s" : "\(1 + (secs - 1) / 60) min" }
