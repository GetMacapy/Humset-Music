import CoreBridge
import Foundation
import Observation

/// Hearts are YouTube likes. Without a sign-in, or offline, a like is kept here and sent once
/// YouTube can take it, so a heart never has to say no.
@Observable
final class Likes {
    nonisolated private struct Waiting: Codable { var track: TrackData; var liked: Bool }

    /// What every heart shows: YouTube's likes as last seen, with the ones still waiting applied.
    private(set) var ids: Set<String> = []
    /// Liked here but not on YouTube yet, newest first.
    private(set) var unsent: [Track] = []

    @ObservationIgnored var say: (String, String?, (() -> Void)?) -> Void = { _, _, _ in }
    @ObservationIgnored var signIn: () -> Void = {}
    @ObservationIgnored var onLike: (Track) -> Void = { _ in }
    @ObservationIgnored private let client: CoreClient
    @ObservationIgnored private let file = Places.support.appendingPathComponent("likes-waiting.json")
    /// Oldest first.
    @ObservationIgnored private var waiting: [Waiting]
    @ObservationIgnored private var sending = false

    init(client: CoreClient) {
        self.client = client
        waiting = file.readJSON([Waiting].self) ?? []
        refresh()
    }

    func has(_ id: String) -> Bool { ids.contains(id) }

    /// Like or unlike; the heart changes at once, YouTube follows.
    func set(_ t: Track, _ on: Bool, quietly: Bool = false) {
        waiting.removeAll { $0.track.id == t.id }
        waiting.append(Waiting(track: TrackData(t), liked: on))
        save()
        refresh()
        if on { onLike(t) }
        if quietly { return catchUp() }
        if on, !client.signedIn {
            say("Liked. It goes to YouTube once you sign in.", "Sign in") { [weak self] in self?.signIn() }
        } else if !on {
            say("Removed from Liked songs.", "Undo") { [weak self] in self?.set(t, true, quietly: true) }
        }
        catchUp()
    }

    func toggle(_ t: Track) { set(t, !has(t.id)) }

    /// Sends what is waiting, oldest first. Called on a change, after signing in and when the
    /// network comes back; never in a loop.
    func catchUp() {
        guard !sending, !waiting.isEmpty, client.signedIn else { return }
        sending = true
        Task {
            defer { sending = false }
            while let w = waiting.first {
                do {
                    try await client.setLiked(w.track.id, liked: w.liked)
                } catch let e as CoreError {
                    switch e {
                    case .Offline, .Timeout, .SignedOut, .RateLimited, .Cancelled: break
                    default: say("YouTube didn't take the like yet: \(e.message)", nil, nil)
                    }
                    break
                } catch { break }
                // It may have been changed again meanwhile; then the newer one waits its turn.
                waiting.removeAll { $0.track.id == w.track.id && $0.liked == w.liked }
                save()
                try? await Task.sleep(for: .milliseconds(250))
            }
            refresh()
        }
    }

    /// Read YouTube's likes again, as last seen here.
    func refresh() {
        var base = Set(client.likedIds())
        for w in waiting { if w.liked { base.insert(w.track.id) } else { base.remove(w.track.id) } }
        if base != ids { ids = base }
        let u = waiting.filter(\.liked).map(\.track.track).reversed() as [Track]
        if u != unsent { unsent = u }
    }

    private func save() { file.writeJSON(waiting) }
}
