import AppKit
import CryptoKit
import ImageIO
import SwiftUI

/// Artwork: fetched at display size, shrunk with ImageIO off the main thread,
/// kept in memory and on disk (capped at 300 MB, oldest removed first).
actor Artwork {
    static let shared = Artwork()

    private let memory = NSCache<NSString, NSImage>()
    private let dir: URL
    private let session: URLSession
    private var inflight: [String: Task<NSImage?, Never>] = [:]
    private static let diskCap: Int64 = 300 * 1024 * 1024

    init() {
        dir = Places.caches.appendingPathComponent("artwork", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        memory.countLimit = 600
        memory.totalCostLimit = 128 * 1024 * 1024
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 10
        config.urlCache = nil
        session = URLSession(configuration: config)
        Task.detached(priority: .background) { [dir] in Artwork.trim(dir) }
    }

    /// YouTube image URLs carry their size; ask for the size we will draw.
    nonisolated static func sized(_ url: String, pixels: Int) -> String {
        guard url.contains("googleusercontent.com") || url.contains("ggpht.com") else { return url }
        if let r = url.range(of: #"=w\d+-h\d+"#, options: .regularExpression) {
            return url.replacingCharacters(in: r, with: "=w\(pixels)-h\(pixels)")
        }
        if let r = url.range(of: #"=s\d+"#, options: .regularExpression) {
            return url.replacingCharacters(in: r, with: "=s\(pixels)")
        }
        return url
    }

    func image(_ raw: String, pixels: Int) async -> NSImage? {
        let url = Self.sized(raw, pixels: pixels)
        let key = "\(pixels)|\(url)"
        if let hit = memory.object(forKey: key as NSString) { return hit }
        if let t = inflight[key] { return await t.value }
        let file = dir.appendingPathComponent(Self.hash(key))
        let session = self.session
        let task = Task<NSImage?, Never>.detached(priority: .userInitiated) {
            var data = try? Data(contentsOf: file)
            if data != nil {
                try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: file.path)
            } else if let u = URL(string: url), let (d, resp) = try? await session.data(from: u),
                      (resp as? HTTPURLResponse)?.statusCode == 200 {
                data = d
                try? d.write(to: file, options: .atomic)
            } else {
                // Offline: a downloaded song's cover was kept apart.
                data = try? Data(contentsOf: Self.kept(raw))
            }
            guard let data else { return nil }
            return Self.downsample(data, pixels: pixels)
        }
        inflight[key] = task
        let img = await task.value
        inflight[key] = nil
        if let img {
            let bytes = Int(img.size.width * img.size.height * 4)
            memory.setObject(img, forKey: key as NSString, cost: bytes)
        }
        return img
    }

    nonisolated private static func kept(_ raw: String) -> URL { Places.covers.appendingPathComponent(hash(sized(raw, pixels: 0))) }

    /// Keep a cover for good, next to the downloaded song it belongs to.
    func keep(_ raw: String) async {
        let file = Self.kept(raw)
        guard !FileManager.default.fileExists(atPath: file.path), let u = URL(string: Self.sized(raw, pixels: 720)),
              let (d, resp) = try? await session.data(from: u), (resp as? HTTPURLResponse)?.statusCode == 200 else { return }
        try? d.write(to: file, options: .atomic)
    }

    /// The cover as a JPEG, for a music file's tags.
    func jpeg(_ raw: String) async -> Data? {
        guard let cg = await image(raw, pixels: 720)?.cgImage(forProposedRect: nil, context: nil, hints: nil) else { return nil }
        return NSBitmapImageRep(cgImage: cg).representation(using: .jpeg, properties: [.compressionFactor: 0.88])
    }

    /// Covers on disk, in bytes.
    nonisolated static var size: Int64 { Places.size(of: Places.caches.appendingPathComponent("artwork")) }

    func clear() {
        memory.removeAllObjects()
        for f in (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? [] {
            try? FileManager.default.removeItem(at: f)
        }
    }

    private var palettes: [String: Palette] = [:]

    /// The cover's base and accent colors, cached per URL.
    func palette(_ url: String) async -> Palette {
        if let p = palettes[url] { return p }
        guard let img = await image(url, pixels: 120),
              let cg = img.cgImage(forProposedRect: nil, context: nil, hints: nil)
        else { return .fallback }
        let p = await Task.detached(priority: .utility) { Palette.extract(from: cg) }.value
        palettes[url] = p
        return p
    }

    nonisolated private static func downsample(_ data: Data, pixels: Int) -> NSImage? {
        guard let src = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary)
        else { return nil }
        let opts: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: pixels,
        ]
        guard let cg = CGImageSourceCreateThumbnailAtIndex(src, 0, opts as CFDictionary) else { return nil }
        return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
    }

    nonisolated private static func hash(_ s: String) -> String {
        SHA256.hash(data: Data(s.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    nonisolated private static func trim(_ dir: URL) {
        let fm = FileManager.default
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? fm.contentsOfDirectory(at: dir, includingPropertiesForKeys: keys) else { return }
        var entries = files.compactMap { u -> (URL, Date, Int64)? in
            guard let v = try? u.resourceValues(forKeys: Set(keys)) else { return nil }
            return (u, v.contentModificationDate ?? .distantPast, Int64(v.fileSize ?? 0))
        }
        var total = entries.reduce(0) { $0 + $1.2 }
        guard total > diskCap else { return }
        entries.sort { $0.1 < $1.1 }
        for (u, _, size) in entries where total > diskCap {
            try? fm.removeItem(at: u)
            total -= size
        }
    }
}

struct ArtworkView: View {
    let url: String?
    var size: CGFloat
    var corner: CGFloat = 6
    var circle = false
    @Environment(\.displayScale) private var scale
    @State private var image: NSImage?

    var body: some View {
        ZStack {
            Rectangle().fill(.veil(0.07))
            if let image {
                Image(nsImage: image).resizable().aspectRatio(contentMode: .fill)
                    .transition(.opacity)
            } else {
                Image(systemName: "music.note").foregroundStyle(.ink3).font(.system(size: size * 0.3))
            }
        }
        .frame(width: size, height: size)
        .clipShape(circle ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: HumsetMusic.corner(corner), style: .continuous)))
        .task(id: url) {
            image = nil
            guard let url else { return }
            let img = await Artwork.shared.image(url, pixels: Int(size * scale))
            withAnimation(.easeOut(duration: 0.25)) { image = img }
        }
    }
}
