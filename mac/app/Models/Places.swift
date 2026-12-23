import Foundation

/// Where the app keeps its files. HUMSET_TEST_DATA points a test copy at a folder of its own;
/// such a copy also stays off the network link with the phone and out of the Keychain.
nonisolated enum Places {
    static let test: URL? = ProcessInfo.processInfo.environment["HUMSET_TEST_DATA"].map { URL(fileURLWithPath: $0, isDirectory: true) }

    static let support = made(test?.appendingPathComponent("support", isDirectory: true)
        ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("Humset Music", isDirectory: true))

    static let caches = made(test?.appendingPathComponent("caches", isDirectory: true)
        ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("Humset Music", isDirectory: true))

    static let downloads = made(support.appendingPathComponent("downloads", isDirectory: true))
    /// Covers of downloaded songs, for when the network can't give them.
    static let covers = made(downloads.appendingPathComponent("covers", isDirectory: true))

    static var music: URL {
        (test ?? FileManager.default.urls(for: .musicDirectory, in: .userDomainMask)[0]).appendingPathComponent("Humset Music", isDirectory: true)
    }

    private static func made(_ u: URL) -> URL {
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        return u
    }

    static func size(of dir: URL) -> Int64 {
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.fileSizeKey])) ?? []
        return files.reduce(0) { $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0) }
    }
}
