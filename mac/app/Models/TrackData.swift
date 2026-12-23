import CoreBridge
import CoreTransferable
import Foundation

/// A song as JSON, in the same shape the Android app writes.
nonisolated struct TrackData: Codable, Sendable, Hashable {
    struct Named: Codable, Sendable, Hashable { var id: String?; var name: String }
    var id: String
    var title: String
    var artists: [Named]
    var album: Named?
    var secs: UInt32?
    var thumb: String?
    var explicit: Bool?
    var catalogAudio: Bool?

    init(_ t: Track) {
        id = t.id; title = t.title
        artists = t.artists.map { Named(id: $0.id, name: $0.name) }
        album = t.album.map { Named(id: $0.id, name: $0.name) }
        secs = t.durationSecs; thumb = t.thumbnail; explicit = t.explicit
        catalogAudio = t.catalogAudio
    }

    var track: Track {
        Track(id: id, title: title, artists: artists.map { ArtistRef(id: $0.id, name: $0.name) },
              album: album.map { AlbumRef(id: $0.id, name: $0.name) }, durationSecs: secs, thumbnail: thumb,
              explicit: explicit ?? false, unavailable: false, catalogAudio: catalogAudio)
    }
}

/// Songs being dragged: onto a playlist here, or as links to anywhere else.
nonisolated struct SongDrag: Codable, Sendable, Transferable {
    var tracks: [TrackData]
    init(_ t: [Track]) { tracks = t.map(TrackData.init) }

    static var transferRepresentation: some TransferRepresentation {
        CodableRepresentation(contentType: .json)
        ProxyRepresentation { d in d.tracks.map { "https://music.youtube.com/watch?v=\($0.id)" }.joined(separator: "\n") }
    }
}

nonisolated extension URL {
    /// Reads a list kept as JSON. A file that can't be read is kept beside the new one, not written over.
    func readJSON<T: Decodable>(_ type: T.Type) -> T? {
        guard let d = try? Data(contentsOf: self) else { return nil }
        if let v = try? JSONDecoder().decode(type, from: d) { return v }
        let aside = appendingPathExtension("unreadable")
        try? FileManager.default.removeItem(at: aside)
        try? FileManager.default.copyItem(at: self, to: aside)
        return nil
    }

    func writeJSON<T: Encodable>(_ v: T) {
        guard let d = try? JSONEncoder().encode(v) else { return }
        try? d.write(to: self, options: .atomic)
    }
}

func songs(_ n: Int) -> String { n == 1 ? "1 song" : "\(n) songs" }
