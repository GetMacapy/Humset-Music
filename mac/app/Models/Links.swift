import CoreBridge
import Foundation

/// What a YouTube or YouTube Music link points at.
enum MusicLink: Equatable {
    case page(PageId)
    case song(String)

    private static let hosts: Set = ["youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"]

    /// Reads a link, or the text around one. Nil when there's nothing to open here.
    static func read(_ text: String) -> MusicLink? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let raw: String
        if let r = t.range(of: #"https?://\S+"#, options: .regularExpression) {
            raw = String(t[r])
        } else if t.contains("youtu"), t.contains("/"), !t.contains(" ") {
            raw = "https://" + t
        } else { return nil }
        guard let u = URLComponents(string: raw.trimmingCharacters(in: CharacterSet(charactersIn: ".,)"))),
              let host = u.host?.lowercased(), hosts.contains(host) else { return nil }
        func ok(_ s: String?) -> String? { s.flatMap { $0.range(of: #"^[\w-]{2,64}$"#, options: .regularExpression) == nil ? nil : $0 } }
        func param(_ n: String) -> String? { ok(u.queryItems?.first { $0.name == n }?.value) }
        let parts = u.path.split(separator: "/").map(String.init)
        let list = param("list")
        let video = host == "youtu.be" ? ok(parts.first)
            : param("v") ?? (["shorts", "live"].contains(parts.first) ? ok(parts.dropFirst().first) : nil)
        if list == "LM" { return .page(.likedSongs) }
        // Lists that begin RD are made up on the spot from a song; its radio is the same thing.
        if let list, !list.hasPrefix("RD") || list.hasPrefix("RDCLAK") { return .page(.playlist(id: list)) }
        if let video { return .song(video) }
        guard let id = ok(parts.dropFirst().first) else { return nil }
        switch parts.first {
        case "channel": return .page(.artist(id: id))
        case "browse":
            if id.hasPrefix("MPRE") { return .page(.album(id: id)) }
            if id.hasPrefix("VL") { return .page(.playlist(id: String(id.dropFirst(2)))) }
            if id.hasPrefix("UC") { return .page(.artist(id: id)) }
            return nil
        default: return nil
        }
    }
}
