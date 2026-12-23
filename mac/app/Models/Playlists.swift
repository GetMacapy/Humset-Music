import CoreBridge
import Foundation
import Observation

struct LocalPlaylist: Identifiable, Equatable {
    let id: String
    var name: String
    var tracks: [Track]

    /// Up to four different covers, for the playlist's own.
    var covers: [String] {
        var out: [String] = []
        for case let c? in tracks.map(\.thumbnail) where !out.contains(c) {
            out.append(c)
            if out.count == 4 { break }
        }
        return out
    }
    var seconds: Int { tracks.reduce(0) { $0 + Int($1.durationSecs ?? 0) } }
}

/// Playlists kept on this Mac, with no account needed.
@Observable
final class Playlists {
    nonisolated struct Stored: Codable { var id: String; var name: String; var tracks: [TrackData] }

    private(set) var all: [LocalPlaylist] = []
    @ObservationIgnored var onChange: (() -> Void)?
    @ObservationIgnored private let file = Places.support.appendingPathComponent("playlists.json")

    init() { all = (file.readJSON([Stored].self) ?? []).map(Self.read) }

    private static func read(_ s: Stored) -> LocalPlaylist { LocalPlaylist(id: s.id, name: s.name, tracks: s.tracks.map(\.track)) }

    var stored: [Stored] { all.map { Stored(id: $0.id, name: $0.name, tracks: $0.tracks.map(TrackData.init)) } }

    subscript(id: String) -> LocalPlaylist? { all.first { $0.id == id } }

    private func edit(_ change: (inout [LocalPlaylist]) -> Void) {
        change(&all)
        file.writeJSON(stored)
        onChange?()
    }

    private func editOne(_ id: String, _ change: (inout LocalPlaylist) -> Void) {
        edit { l in if let i = l.firstIndex(where: { $0.id == id }) { change(&l[i]) } }
    }

    @discardableResult
    func create(_ name: String, _ tracks: [Track] = []) -> String {
        let id = UUID().uuidString.lowercased()
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        edit { $0.append(LocalPlaylist(id: id, name: n.isEmpty ? "New playlist" : n, tracks: Self.distinct(tracks))) }
        return id
    }

    func rename(_ id: String, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !n.isEmpty { editOne(id) { $0.name = n } }
    }

    /// Takes the playlist away and says where it was, so it can be put back.
    func delete(_ id: String) -> (LocalPlaylist, Int)? {
        guard let i = all.firstIndex(where: { $0.id == id }) else { return nil }
        let p = all[i]
        edit { $0.remove(at: i) }
        return (p, i)
    }

    func restore(_ p: LocalPlaylist, at i: Int) {
        guard self[p.id] == nil else { return }
        edit { $0.insert(p, at: min(max(i, 0), $0.count)) }
    }

    /// How many of the songs were new to the playlist.
    @discardableResult
    func add(_ tracks: [Track], to id: String) -> Int {
        guard let p = self[id] else { return 0 }
        var have = Set(p.tracks.map(\.id))
        let fresh = tracks.filter { have.insert($0.id).inserted }
        if !fresh.isEmpty { editOne(id) { $0.tracks += fresh } }
        return fresh.count
    }

    func remove(_ trackId: String, from id: String) { editOne(id) { $0.tracks.removeAll { $0.id == trackId } } }

    func setTracks(_ t: [Track], of id: String) { editOne(id) { $0.tracks = t } }

    func moveTrack(_ from: Int, to: Int, in id: String) {
        editOne(id) { p in
            guard p.tracks.indices.contains(from), p.tracks.indices.contains(to), from != to else { return }
            p.tracks.insert(p.tracks.remove(at: from), at: to)
        }
    }

    /// The playlists from a backup, in place of these.
    func replace(_ s: [Stored]) { edit { $0 = s.filter { $0.id != "favorites" }.map(Self.read) } }

    private static func distinct(_ t: [Track]) -> [Track] {
        var seen = Set<String>()
        return t.filter { seen.insert($0.id).inserted }
    }
}
