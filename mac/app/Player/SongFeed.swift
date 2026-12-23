import AVFoundation
import CoreBridge

/// Songs streamed before, kept on disk up to a size the settings give.
nonisolated enum StreamCache {
    private static let maintenance = DispatchQueue(label: "local.humset.stream-cache", qos: .utility)
    static let dir: URL = {
        let u = Places.caches.appendingPathComponent("streams", isDirectory: true)
        try? FileManager.default.createDirectory(at: u, withIntermediateDirectories: true)
        // Halves of songs from the last run; nothing can use them now.
        for f in (try? FileManager.default.contentsOfDirectory(at: u, includingPropertiesForKeys: nil)) ?? [] where f.pathExtension == "part" {
            try? FileManager.default.removeItem(at: f)
        }
        return u
    }()

    static func path(_ id: String, low: Bool) -> URL { dir.appendingPathComponent("\(Downloads.plain(id))-\(low ? "low" : "high").m4a") }

    /// The whole song, if it's here; the better copy serves either quality.
    static func file(_ id: String, low: Bool) -> URL? {
        for f in low ? [path(id, low: false), path(id, low: true)] : [path(id, low: false)] where FileManager.default.fileExists(atPath: f.path) {
            return f
        }
        return nil
    }

    /// Marks a song as played now, so it's among the last to go.
    static func touch(_ f: URL) { try? FileManager.default.setAttributes([.modificationDate: Date.now], ofItemAtPath: f.path) }

    /// Removes the songs not played for longest until the rest fit. The last hour's stay: one may be playing.
    static func trim(toMB mb: Int, sparing: TimeInterval = 3600) {
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey]
        let files = ((try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: Array(keys))) ?? [])
            .filter { $0.pathExtension == "m4a" }
            .compactMap { f in (try? f.resourceValues(forKeys: keys)).map { (f, Int64($0.fileSize ?? 0), $0.contentModificationDate ?? .distantPast) } }
            .sorted { $0.2 < $1.2 }
        var total = files.reduce(Int64(0)) { $0 + $1.1 }
        for (f, size, date) in files where total > Int64(mb) * 1_000_000 && date.timeIntervalSinceNow < -sparing {
            try? FileManager.default.removeItem(at: f)
            total -= size
        }
    }

    static func clear() { trim(toMB: 0, sparing: 60) }

    static func trimLater(toMB mb: Int) { maintenance.async { trim(toMB: mb) } }
}

/// Where the bytes in an HTTP response actually belong in the audio file.
nonisolated struct StreamResponse {
    let bytes: Range<Int>
    let length: Int

    init?(_ response: HTTPURLResponse, requested: Range<Int>, knownLength: Int?) {
        switch response.statusCode {
        case 200:
            // Some servers ignore Range. Their response starts at zero even after a seek.
            let size = Int(exactly: response.expectedContentLength).flatMap { $0 > 0 ? $0 : nil } ?? knownLength
            guard let size, size > 0, knownLength == nil || knownLength == size else { return nil }
            (bytes, length) = (0..<size, size)
        case 206:
            guard let header = response.value(forHTTPHeaderField: "Content-Range"),
                  header.hasPrefix("bytes "),
                  let slash = header.lastIndex(of: "/"),
                  let size = Int(header[header.index(after: slash)...]),
                  let dash = header[..<slash].firstIndex(of: "-"),
                  let start = Int(header.dropFirst(6)[..<dash]),
                  let end = Int(header[header.index(after: dash)..<slash]),
                  start == requested.lowerBound, start <= end, end < size, end < requested.upperBound,
                  knownLength == nil || knownLength == size else { return nil }
            (bytes, length) = (start..<end + 1, size)
        default:
            return nil
        }
    }
}

/// Hands one song to AVPlayer and keeps it. Left alone, the player opens a stream with a string of
/// small requests, and when YouTube turns a link down halfway it waits forever. This asks for the
/// song once, in order, passes bytes on as they come, and carries on with a fresh link if it must.
/// (Asking for several parts at the same time gets half the links refused; measured 2026-12-21.)
/// Everything here runs on `queue`.
nonisolated final class SongFeed: NSObject, AVAssetResourceLoaderDelegate, @unchecked Sendable {
    static let queue = DispatchQueue(label: "local.humset.feed", qos: .userInitiated)

    let asset: AVURLAsset
    private var url: URL
    private var headers: [Header]
    private let part: URL
    private let done: URL
    private let limitMB: Int
    private let mime: String
    private var disk: FileHandle?
    private var have = IndexSet()
    private var total: Int?
    private var waiting: [AVAssetResourceLoadingRequest] = []
    private var task: URLSessionDataTask?
    private var at = 0
    private var goal = 0
    private var failures = 0
    private var retry: DispatchWorkItem?
    private var online = true
    private var failed = false
    private var invalidResponse = false
    private var receivingWholeFile = false
    private var priority: Float
    private var closed = false
    private var turn = 0
    private var renewals = 0
    private var renewing = false
    /// Looks up a fresh link. YouTube turns some down after the first piece.
    private let renew: @Sendable () async -> AudioStream?
    /// Told when the song can't go on.
    private let lost: @MainActor (SongFeed) -> Void

    init?(_ s: AudioStream, low: Bool, limitMB: Int, preloading: Bool, online: Bool,
          renew: @escaping @Sendable () async -> AudioStream?, lost: @escaping @MainActor (SongFeed) -> Void) {
        // AVPlayer handles other containers directly, including MP3 streams.
        guard s.mime == "audio/mp4", let url = URL(string: s.url), url.scheme == "https",
              let fake = URL(string: "humset-song://play/song.m4a") else { return nil }
        (self.url, headers, self.limitMB, self.renew, self.lost) = (url, s.httpHeaders, limitMB, renew, lost)
        self.online = online
        mime = s.mime
        priority = preloading ? URLSessionTask.lowPriority : URLSessionTask.highPriority
        done = StreamCache.path(s.trackId, low: low)
        part = StreamCache.dir.appendingPathComponent(UUID().uuidString + ".part")
        guard FileManager.default.createFile(atPath: part.path, contents: nil), let h = try? FileHandle(forUpdating: part) else { return nil }
        disk = h
        total = Self.length(url)
        asset = AVURLAsset(url: fake)
        super.init()
        asset.resourceLoader.setDelegate(self, queue: Self.queue)
        Self.queue.async { self.get(from: 0) }
    }

    func prioritize() {
        Self.queue.async { [self] in
            priority = URLSessionTask.highPriority
            task?.priority = priority
        }
    }

    func networkChanged(online: Bool) {
        Self.queue.async { [self] in
            self.online = online
            retry?.cancel()
            retry = nil
            if online {
                failures = 0
                if task == nil { steer() }
            } else {
                // Preserve the bytes AVPlayer can still play, even while no request can run.
                stop()
            }
        }
    }

    /// The song is over or was skipped.
    func close() {
        Self.queue.async { [self] in
            closed = true
            retry?.cancel()
            retry = nil
            stop()
            for r in waiting where !r.isFinished { r.finishLoading(with: URLError(.cancelled)) }
            waiting = []
            try? disk?.close()
            disk = nil
            try? FileManager.default.removeItem(at: part)
        }
    }

    // MARK: - What the player asks for

    func resourceLoader(_ l: AVAssetResourceLoader, shouldWaitForLoadingOfRequestedResource r: AVAssetResourceLoadingRequest) -> Bool {
        guard !closed, !failed else { return false }
        waiting.append(r)
        log("ask \(r.dataRequest?.requestedOffset ?? -1) + \(r.dataRequest?.requestedLength ?? -1)")
        serve()
        // The player hops from header to header and changes its mind within milliseconds.
        turn += 1
        let mine = turn
        Self.queue.asyncAfter(deadline: .now() + 0.08) { [weak self] in if let self, mine == turn { steer() } }
        return true
    }

    func resourceLoader(_ l: AVAssetResourceLoader, didCancel r: AVAssetResourceLoadingRequest) {
        waiting.removeAll { $0 === r }
    }

    private func serve() {
        guard let total, let disk else { return }
        waiting.removeAll { r in
            if let info = r.contentInformationRequest {
                info.contentType = AVFileType.m4a.rawValue
                info.contentLength = Int64(total)
                info.isByteRangeAccessSupported = true
            }
            guard let d = r.dataRequest else { r.finishLoading(); return true }
            let end = Self.end(d, total)
            while Int(d.currentOffset) < end {
                let from = Int(d.currentOffset)
                guard let run = have.rangeView.first(where: { $0.contains(from) }) else { return false }
                let n = min(run.upperBound, end, from + 512 * 1024) - from
                guard (try? disk.seek(toOffset: UInt64(from))) != nil, let bytes = try? disk.read(upToCount: n), !bytes.isEmpty else { return false }
                d.respond(with: bytes)
            }
            r.finishLoading()
            return true
        }
    }

    private static func end(_ d: AVAssetResourceLoadingDataRequest, _ total: Int) -> Int {
        d.requestsAllDataToEndOfResource ? total : min(total, Int(d.requestedOffset) + d.requestedLength)
    }

    // MARK: - Fetching

    /// Makes sure what's being fetched is what the player waits for; the newest request matters most.
    private func steer() {
        guard online, !closed, !failed, retry == nil, !renewing else { return }
        if receivingWholeFile, task != nil { return }
        guard let total else { return get(from: 0) }
        for r in waiting.reversed() {
            guard let d = r.dataRequest, let miss = gap(from: Int(d.currentOffset), total), miss < Self.end(d, total) else { continue }
            if task != nil, miss >= at, miss < goal, miss - at < 384 * 1024 { return }
            stop()
            return get(from: miss)
        }
        if task == nil, let miss = gap(from: 0, total) { get(from: miss) }
    }

    /// The first byte at or after `from` that isn't here yet.
    private func gap(from: Int, _ total: Int) -> Int? {
        guard from < total else { return nil }
        guard let run = have.rangeView.first(where: { $0.contains(from) }) else { return from }
        return run.upperBound < total ? run.upperBound : nil
    }

    private func get(from: Int) {
        log("get \(from) free \(task == nil) closed \(closed)")
        guard online, !closed, !failed, !renewing, retry == nil, task == nil else { return }
        // Longer pieces than this are slowed down.
        var to = from + 8 * 1024 * 1024
        if let total { to = min(to, total) }
        if let next = have.rangeView.first(where: { $0.lowerBound > from && $0.count > 64 * 1024 }) { to = min(to, next.lowerBound) }
        guard to > from else { return }
        (at, goal) = (from, to)
        invalidResponse = false
        receivingWholeFile = false
        task = FeedLine.shared.start(ask(from, to), for: self, priority: priority)
    }

    private func ask(_ from: Int, _ to: Int) -> URLRequest {
        var r = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 10)
        for h in headers { r.setValue(h.value, forHTTPHeaderField: h.name) }
        r.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        r.setValue("bytes=\(from)-\(to - 1)", forHTTPHeaderField: "Range")
        return r
    }

    private func log(_ s: @autoclosure () -> String) {
        #if HUMSET_TEST
        print("FEED", part.lastPathComponent.prefix(4), s()); fflush(stdout)
        #endif
    }

    private func stop() {
        guard let t = task else { return }
        task = nil
        FeedLine.shared.drop(t)
    }

    fileprivate func opened(_ t: URLSessionTask, _ resp: URLResponse) -> Bool {
        guard t === task, let http = resp as? HTTPURLResponse else { return false }
        guard let response = StreamResponse(http, requested: at..<goal, knownLength: total) else {
            invalidResponse = (200..<300).contains(http.statusCode)
            return false
        }
        total = response.length
        receivingWholeFile = http.statusCode == 200
        (at, goal) = (response.bytes.lowerBound, response.bytes.upperBound)
        return true
    }

    fileprivate func got(_ t: URLSessionTask, _ data: Data) {
        guard t === task, let disk else { return }
        guard data.count <= goal - at else { return give(up: URLError(.badServerResponse)) }
        let bytes = at..<at + data.count
        do {
            try disk.seek(toOffset: UInt64(at))
            try disk.write(contentsOf: data)
        } catch { return give(up: error) }
        if !have.contains(integersIn: bytes) { failures = 0 }
        have.insert(integersIn: bytes)
        at += data.count
        serve()
    }

    fileprivate func ended(_ t: URLSessionTask, _ error: (any Error)?) {
        log("ended mine \(t === task) at \(at) goal \(goal) of \(total ?? -1) \((t.response as? HTTPURLResponse)?.statusCode ?? 0) \((error as? URLError)?.code.rawValue ?? 0)")
        guard t === task else { return }
        task = nil
        guard !invalidResponse else { return give(up: URLError(.badServerResponse)) }
        if let total, have.contains(integersIn: 0..<total) { return keep() }
        if at >= goal { return steer() }
        // A refused link doesn't get better: ask for a fresh one. A broken connection does: a VPN
        // reconnecting cuts every connection for a moment. Keep trying, a little slower each time,
        // while the player plays what it has; it shows it's waiting if that runs out.
        let status = (t.response as? HTTPURLResponse)?.statusCode ?? 0
        failures += 1
        let rejected = (400..<500).contains(status) && status != 408 && status != 429
        if rejected, renewals < 2 { return freshen() }
        if rejected || failures > 8 { return give(up: error ?? URLError(.badServerResponse)) }
        let wait = min(0.5 * Double(1 << min(failures - 1, 4)), 5)
        let next = DispatchWorkItem { [weak self] in
            self?.retry = nil
            self?.steer()
        }
        retry = next
        Self.queue.asyncAfter(deadline: .now() + wait, execute: next)
    }

    /// Goes on with a new link to the same file, from the same byte.
    private func freshen() {
        renewals += 1
        renewing = true
        log("fresh link \(renewals)")
        Task { [renew] in
            let s = await renew()
            Self.queue.async { [self] in
                renewing = false
                guard !closed, !failed else { return }
                if !online {
                    renewals -= 1
                    return
                }
                guard let s, s.mime == mime, let u = URL(string: s.url), u.scheme == "https",
                      let format = Self.parameter("itag", in: url), Self.parameter("itag", in: u) == format,
                      let n = Self.length(u), n == total else {
                    return give(up: URLError(.noPermissionsToReadFile))
                }
                (url, headers, failures) = (u, s.httpHeaders, 0)
                steer()
            }
        }
    }

    private static func length(_ u: URL) -> Int? {
        parameter("clen", in: u).flatMap(Int.init).flatMap { $0 > 0 ? $0 : nil }
    }

    private static func parameter(_ name: String, in url: URL) -> String? {
        URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
    }

    private func give(up error: any Error) {
        stop()
        failed = true
        retry?.cancel()
        retry = nil
        let lost = lost
        DispatchQueue.main.async { lost(self) }
        for r in waiting where !r.isFinished { r.finishLoading(with: error) }
        waiting = []
    }

    /// All of it is here: from now on it plays from disk.
    private func keep() {
        serve()
        // Publishing the complete file is atomic. Directory scans never block the feed queue.
        guard rename(part.path, done.path) == 0 else { return }
        StreamCache.trimLater(toMB: limitMB)
    }
}

/// One session for every feed, so the connection to the audio host is used again.
private nonisolated final class FeedLine: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    static let shared = FeedLine()
    private var feeds: [Int: SongFeed] = [:]
    private var session = URLSession.shared

    override init() {
        super.init()
        let q = OperationQueue()
        q.underlyingQueue = SongFeed.queue
        q.maxConcurrentOperationCount = 1
        let c = URLSessionConfiguration.ephemeral
        c.urlCache = nil
        c.httpShouldSetCookies = false
        session = URLSession(configuration: c, delegate: self, delegateQueue: q)
    }

    func start(_ r: URLRequest, for feed: SongFeed, priority: Float) -> URLSessionDataTask {
        let t = session.dataTask(with: r)
        t.priority = priority
        feeds[t.taskIdentifier] = feed
        t.resume()
        return t
    }

    func drop(_ t: URLSessionTask) {
        feeds[t.taskIdentifier] = nil
        t.cancel()
    }

    func urlSession(_ s: URLSession, dataTask t: URLSessionDataTask, didReceive resp: URLResponse, completionHandler ok: @escaping (URLSession.ResponseDisposition) -> Void) {
        ok(feeds[t.taskIdentifier]?.opened(t, resp) == true ? .allow : .cancel)
    }
    func urlSession(_ s: URLSession, dataTask t: URLSessionDataTask, didReceive data: Data) { feeds[t.taskIdentifier]?.got(t, data) }
    func urlSession(_ s: URLSession, task t: URLSessionTask, didCompleteWithError e: (any Error)?) {
        feeds.removeValue(forKey: t.taskIdentifier)?.ended(t, e)
    }
}
