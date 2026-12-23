import AppKit
import AVFoundation
import Combine
import CoreAudio
import CoreBridge
import Observation
import os

private let log = Logger(subsystem: "local.humset.app", category: "player")

/// Plays the queue that Rust owns. Exactly one status is shown at a time.
///
/// Every play request gets a new load token; events carrying an older token are
/// ignored, so a slow lookup for the previous song can never overwrite the current one.
@Observable
final class PlayerController {
    enum Sleep: Equatable { case at(Date), endOfSong }

    enum Status: Equatable {
        case idle, loading, playing, paused, buffering
        case failed(String)

        var isActive: Bool { self == .playing || self == .buffering || self == .loading }
        var isFailed: Bool { if case .failed = self { true } else { false } }
    }

    private(set) var status: Status = .idle
    private(set) var queue: QueueSnapshot
    private(set) var current: QueueEntry?
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    /// Goes up when the position jumps, so the phone can be told where it is now.
    private(set) var jumps = 0
    /// The heart of the current song.
    var liked: Bool { current.map { likes.has($0.track.id) } ?? false }
    /// When the music stops by itself, if a timer is set.
    private(set) var sleep: Sleep?
    /// Tracks marked unplayable this session.
    private(set) var unavailable: Set<String> = []
    /// Click to sound for the last start, in milliseconds.
    private(set) var lastStartMs: Int?
    var volume: Float {
        didSet {
            applyGain()
            UserDefaults.standard.set(volume, forKey: "volume")
        }
    }

    /// Called when lookups fail for every song, so the app can say playback is broken.
    @ObservationIgnored var onBroken: ((String) -> Void)?
    @ObservationIgnored var onError: ((String) -> Void)?

    @ObservationIgnored let client: CoreClient
    @ObservationIgnored private let likes: Likes
    @ObservationIgnored private let net: Net
    /// The downloaded file of a song, if there is one.
    @ObservationIgnored var localFile: (String) -> URL? = { _ in nil }
    @ObservationIgnored private let player = AVQueuePlayer()
    /// Falls from 1 to 0 as the sleep timer fades the music out.
    @ObservationIgnored private var sleepGain: Float = 1
    @ObservationIgnored private var sleepTask: Task<Void, Never>?
    /// Adds songs like the last one when the queue runs out.
    @ObservationIgnored private var moreTask: Task<Void, Never>?
    @ObservationIgnored private var moreSeed: String?
    /// Runs only while fades or silence need a closer look than four times a second.
    @ObservationIgnored private var closeLook: Task<Void, Never>?
    @ObservationIgnored private var rushing = false
    @ObservationIgnored private let output = OutputWatch()
    @ObservationIgnored private var token: UInt64 = 0
    @ObservationIgnored private var items: [ObjectIdentifier: (uid: UInt64, token: UInt64)] = [:]
    /// Each item's length as YouTube gives it, in seconds.
    @ObservationIgnored private var lengths: [ObjectIdentifier: Double] = [:]
    @ObservationIgnored private var feeds: [ObjectIdentifier: SongFeed] = [:]
    @ObservationIgnored private var itemWatch: [ObjectIdentifier: AnyCancellable] = [:]
    @ObservationIgnored private var currentItem: AVPlayerItem?
    @ObservationIgnored private var preloaded: (uid: UInt64, item: AVPlayerItem)?
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    @ObservationIgnored private var preloadTask: Task<Void, Never>?
    @ObservationIgnored private var watchdog: Task<Void, Never>?
    @ObservationIgnored private var retried = false
    @ObservationIgnored private var failStreak = 0
    /// Set while a song waits for something that passes on its own.
    private(set) var waiting: Waiting?
    enum Waiting: Equatable { case network, youtube }
    @ObservationIgnored private var waitTask: Task<Void, Never>?
    @ObservationIgnored private var waitStep = 0
    @ObservationIgnored private var plainLoad: Set<String> = []
    @ObservationIgnored private var helperFailStreak = 0
    @ObservationIgnored private var pendingSeek: Double?
    /// A song that is already playing on the phone: where it was, and when.
    @ObservationIgnored private var live: (start: Double, since: ContinuousClock.Instant)?
    @ObservationIgnored private var startedAt: ContinuousClock.Instant?
    @ObservationIgnored private var bag: Set<AnyCancellable> = []
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var activity: NSObjectProtocol?
    @ObservationIgnored private var nowPlaying: NowPlaying?
    @ObservationIgnored private var lastSave = Date.distantPast
    @ObservationIgnored private var resumeAt: Double = 0

    init(client: CoreClient, likes: Likes, net: Net) {
        self.client = client
        self.likes = likes
        self.net = net
        self.queue = client.queue()
        let v = UserDefaults.standard.object(forKey: "volume") as? Float ?? 0.8
        self.volume = v
        player.volume = v
        player.actionAtItemEnd = .advance
        player.automaticallyWaitsToMinimizeStalling = true
        if let idx = queue.current, idx < queue.entries.count {
            current = queue.entries[Int(idx)]
            duration = Double(current?.track.durationSecs ?? 0)
            if UInt64(UserDefaults.standard.integer(forKey: "resumeUid")) == current?.uid {
                resumeAt = UserDefaults.standard.double(forKey: "resumePosition")
                position = resumeAt
            }
        }
        observe()
        applyPrefs(nil, prefs)
        PrefStore.shared.onChange { [weak self] old, new in self?.applyPrefs(old, new) }
        output.lost = { [weak self] in
            if prefs.pauseOnUnplug, self?.status.isActive == true { self?.pause() }
        }
        nowPlaying = NowPlaying(player: self)
        nowPlaying?.update()
    }

    // MARK: - Observation

    private func observe() {
        player.publisher(for: \.timeControlStatus)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] s in self?.timeControlChanged(s) }
            .store(in: &bag)

        NotificationCenter.default.publisher(for: AVPlayerItem.didPlayToEndTimeNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] n in
                guard let item = n.object as? AVPlayerItem else { return }
                self?.itemEnded(item)
            }
            .store(in: &bag)

        NotificationCenter.default.publisher(for: AVPlayerItem.failedToPlayToEndTimeNotification)
            .receive(on: DispatchQueue.main)
            .sink { [weak self] n in
                guard let item = n.object as? AVPlayerItem else { return }
                let error = n.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
                self?.itemFailed(item, reason: error?.localizedDescription ?? "The stream stopped.", network: Net.isConnectionError(error))
            }
            .store(in: &bag)

        let interval = CMTime(seconds: 0.25, preferredTimescale: 600)
        timeObserver = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
    }

    private func tick(_ time: CMTime) {
        guard currentItem != nil, player.currentItem === currentItem else { return }
        let s = time.seconds
        if pendingSeek == nil, s.isFinite, position != s { position = s }
        applyGain()
        if let item = currentItem { readDuration(item) }
        if Date().timeIntervalSince(lastSave) > 5 {
            lastSave = Date()
            savePosition()
        }
    }

    /// macOS reports some of YouTube's files as exactly twice their length, with nothing in
    /// the second half. Go by the song's own length then, and end the song there.
    private func readDuration(_ item: AVPlayerItem) {
        let d = item.duration.seconds
        guard d.isFinite, d > 0 else { return }
        let known = lengths[ObjectIdentifier(item)] ?? Double(current?.track.durationSecs ?? 0)
        guard known > 10, (1.9...2.1).contains(d / known) else {
            if duration != d { duration = d }
            return
        }
        if !item.forwardPlaybackEndTime.isValid {
            item.forwardPlaybackEndTime = CMTime(seconds: d / 2, preferredTimescale: 600)
        }
        if duration != d / 2 { duration = d / 2 }
    }

    /// Where the song has got to on the phone by now.
    private var liveNow: Double? {
        guard let live else { return nil }
        let at = live.start + (ContinuousClock.now - live.since) / .seconds(1)
        return duration > 2 ? min(at, duration - 2) : at
    }

    /// Loading took a while and the phone played on: catch up with it, if that part is here.
    private func catchUp() {
        guard let want = liveNow, let item = currentItem else { return }
        live = nil
        let t = CMTime(seconds: want, preferredTimescale: 600)
        let have = item.loadedTimeRanges.contains { $0.timeRangeValue.containsTime(t) }
        log.info("moved here: at \(self.player.currentTime().seconds, format: .fixed(precision: 1)), phone at \(want, format: .fixed(precision: 1)), loaded: \(have)")
        if have, want - player.currentTime().seconds > 0.7 {
            position = want
            player.seek(to: t, toleranceBefore: .zero, toleranceAfter: .zero)
        }
    }

    /// Remember the position for the next launch, and for the phone to pick up from.
    private func savePosition() {
        guard let c = current else { return }
        UserDefaults.standard.set(Int(c.uid), forKey: "resumeUid")
        UserDefaults.standard.set(position, forKey: "resumePosition")
        client.notePlayback(position, playing: status.isActive)
    }

    /// The phone left off somewhere newer: show its song and position, ready to play here.
    func adoptHandoff() {
        guard !status.isActive else { return }
        let snap = client.queue()
        queue = snap
        guard let e = entry(at: snap.current, in: snap) else { return stop() }
        setCurrentWithoutPlaying(e)
        let at = client.handoff()?.positionSecs ?? 0
        position = at
        resumeAt = at
        // Saved for relaunch only; telling the core would make this device's copy look newer.
        UserDefaults.standard.set(Int(e.uid), forKey: "resumeUid")
        UserDefaults.standard.set(at, forKey: "resumePosition")
        nowPlaying?.update()
    }

    private func timeControlChanged(_ s: AVPlayer.TimeControlStatus) {
        guard currentItem != nil, player.currentItem === currentItem, player.timeControlStatus == s else { return }
        switch s {
        case .playing:
            watchdog?.cancel()
            if let start = startedAt {
                let d = ContinuousClock.now - start
                lastStartMs = Int(d.components.seconds * 1000 + d.components.attoseconds / 1_000_000_000_000_000)
                log.info("click to sound: \(self.lastStartMs ?? 0) ms")
                startedAt = nil
            }
            catchUp()
            status = .playing
            failStreak = 0
            waiting = nil
            waitStep = 0
            helperFailStreak = 0
            // Only now, so nothing competes with the song you're waiting for.
            if preloaded == nil { preloadNext() }
            addMore()
            lookClosely()
            beginActivity()
            savePosition()
        case .paused:
            if status == .playing || status == .buffering { status = .paused }
            endActivity()
        case .waitingToPlayAtSpecifiedRate:
            if player.reasonForWaitingToPlay == .noItemToPlay { return }
            if status == .playing {
                status = .buffering
                armWatchdog(token)
            }
        @unknown default:
            break
        }
        nowPlaying?.update()
    }

    // MARK: - Starting a track

    private func makeItem(_ s: AudioStream, entry: QueueEntry, token t: UInt64, preloading: Bool = false) -> AVPlayerItem? {
        guard let url = URL(string: s.url) else { return nil }
        let low = prefs.quality == .saver, client = client
        let uid = entry.uid
        // A song whose feed broke plays the way it did before feeds: the player fetches it itself.
        let feed = plainLoad.contains(entry.track.id) ? nil : SongFeed(s, low: low, limitMB: prefs.cacheMb,
                                                                     preloading: preloading, online: net.online) {
            try? await client.stream(s.trackId, low: low, refresh: true)
        } lost: { [weak self] feed in
            guard let self, let item = self.feeds.first(where: { $0.value === feed })?.key else { return }
            self.feedLost(item)
        }
        let item = AVPlayerItem(asset: feed?.asset ?? AVURLAsset(url: url))
        item.audioTimePitchAlgorithm = .spectral
        if url.scheme == "https" { item.preferredForwardBufferDuration = 15 }
        let key = ObjectIdentifier(item)
        items[key] = (uid, t)
        feeds[key] = feed
        if let d = s.durationSecs, d > 0 {
            lengths[key] = d
        } else if s.trackId != entry.track.id {
            // The selected video's length cannot be used to trim this recording.
            lengths[key] = 0
        }
        itemWatch[key] = item.publisher(for: \.status)
            .receive(on: DispatchQueue.main)
            .sink { [weak self, weak item] st in
                guard let self, let item else { return }
                if st == .failed {
                    self.itemFailed(item, reason: item.error?.localizedDescription ?? "The stream was refused.",
                                    network: Net.isConnectionError(item.error))
                    return
                }
                guard st == .readyToPlay else { return }
                self.shape(item)
                if item === self.currentItem, self.status == .loading, let at = self.liveNow ?? self.pendingSeek {
                    self.startAt(at, item: item)
                }
            }
        return item
    }

    /// A copy on this Mac: downloaded, or kept from an earlier stream.
    func onDisk(_ id: String) -> URL? {
        localFile(id) ?? StreamCache.file(client.cachedAudioRecording(id) ?? id, low: prefs.quality == .saver)
    }

    /// Where a song's sound comes from: a file on this Mac, or a fresh link.
    private func source(_ t: Track, refresh: Bool) async throws -> AudioStream {
        let kept = refresh ? nil : localFile(t.id)
        let id = if kept != nil { t.id } else { try await client.audioRecording(t, online: net.online) }
        let low = prefs.quality == .saver
        if !refresh, let f = kept ?? StreamCache.file(id, low: low) ?? (net.online ? nil : StreamCache.file(t.id, low: low)) {
            StreamCache.touch(f)
            return AudioStream(trackId: id, url: f.absoluteString, mime: "audio/mp4", bitrateKbps: nil,
                               durationSecs: id == t.id ? t.durationSecs.map(Double.init) : nil,
                               expiresAt: .max, lookupMs: 0, httpHeaders: [])
        }
        guard net.online else { throw CoreError.Offline }
        return try await client.stream(id, refresh: refresh)
    }

    private func forget(_ item: AVPlayerItem) {
        let key = ObjectIdentifier(item)
        items[key] = nil
        feeds.removeValue(forKey: key)?.close()
        lengths[key] = nil
        itemWatch[key] = nil
    }

    /// Start `entry` from scratch: a fresh token, a lookup, then playback.
    /// With `since`, the song is already playing on the phone and has moved on from `start`
    /// by the time since then; it is picked up where it has got to.
    func play(_ entry: QueueEntry, at start: Double = 0, since: ContinuousClock.Instant? = nil,
              refresh: Bool = false, isRetry: Bool = false) {
        token &+= 1
        let t = token
        waitTask?.cancel()
        if !isRetry {
            retried = false
            waitStep = 0
            waiting = nil
        }
        loadTask?.cancel()
        preloadTask?.cancel()
        watchdog?.cancel()
        player.pause()
        for item in player.items() { forget(item) }
        player.removeAllItems()
        preloaded = nil
        currentItem = nil
        current = entry
        position = start
        pendingSeek = start > 0 ? start : nil
        if !isRetry { live = since.map { (start, $0) } }
        duration = Double(entry.track.durationSecs ?? 0)
        status = .loading
        if !isRetry { startedAt = .now }
        nowPlaying?.update()

        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                let s = try await self.source(entry.track, refresh: refresh)
                guard t == self.token, !Task.isCancelled else { return }
                if self.duration <= 0 || s.trackId != entry.track.id, let d = s.durationSecs, d > 0 { self.duration = d }
                if let at = self.liveNow {
                    self.position = at
                    self.pendingSeek = at
                }
                guard let item = self.makeItem(s, entry: entry, token: t) else {
                    self.handleFailure(CoreError.Helper(detail: "bad link"), token: t)
                    return
                }
                self.currentItem = item
                self.player.insert(item, after: nil)
                if self.pendingSeek == nil {
                    self.start()
                }
                self.armWatchdog(t)
                if !isRetry { self.record(entry.track) }
            } catch {
                guard t == self.token else { return }
                self.handleFailure(error, token: t)
            }
        }
    }

    /// Recover a stalled item, including one that had already started playing.
    private func armWatchdog(_ t: UInt64) {
        watchdog?.cancel()
        watchdog = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard let self, !Task.isCancelled, t == self.token else { return }
            guard self.status == .loading || self.status == .buffering else { return }
            if !self.net.online || self.retried { return self.waitForNetwork(t) }
            log.warning("Playback stalled for 12 seconds; reopening the stream")
            if let id = self.current?.track.id { self.plainLoad.insert(id) }
            self.recover(reason: "The stream stopped responding.")
        }
    }

    // MARK: - Gapless: the next song is loaded before this one ends

    private func preloadNext() {
        preloadTask?.cancel()
        guard let next = queue.next, current != nil, sleep != .endOfSong else { return }
        let t = token
        preloadTask = Task { [weak self] in
            guard let self else { return }
            // This song plays on for minutes: time enough to try again, so a refusal or a dropped
            // connection is over before anyone hears it.
            var found: AudioStream?
            while found == nil {
                do {
                    found = try await self.source(next.track, refresh: false)
                } catch {
                    if Task.isCancelled { return }
                    if case .Unavailable? = error as? CoreError { return }
                    try? await Task.sleep(for: .seconds(max(self.client.refusedFor() + 1, 20)))
                }
                guard t == self.token, !Task.isCancelled, self.queue.next?.uid == next.uid else { return }
            }
            guard let s = found else { return }
            guard t == self.token, !Task.isCancelled, self.queue.next?.uid == next.uid,
                  self.preloaded == nil, let cur = self.currentItem,
                  let item = self.makeItem(s, entry: next, token: t, preloading: true)
            else { return }
            if self.player.canInsert(item, after: cur) {
                self.player.insert(item, after: cur)
                self.preloaded = (next.uid, item)
            } else {
                self.forget(item)
            }
        }
    }

    /// The queue changed: make sure the preloaded item is still the right one.
    private func refreshPreload() {
        if let p = preloaded, p.uid != queue.next?.uid {
            player.remove(p.item)
            forget(p.item)
            preloaded = nil
        }
        if preloaded == nil, currentItem != nil { preloadNext() }
    }

    private func itemEnded(_ item: AVPlayerItem) {
        guard let info = items[ObjectIdentifier(item)], info.token == token, info.uid == current?.uid else { return }
        forget(item)
        // Songs like this one may still be on their way.
        if sleep != .endOfSong, canExtend, let more = addMore() {
            let t = token
            status = .buffering
            Task {
                await more.value
                if t == self.token { self.goOn() }
            }
            return
        }
        goOn()
    }

    private func goOn() {
        let snap = client.apply(.trackEnded)
        queue = snap
        if sleep == .endOfSong {
            sleep = nil
            if let e = entry(at: snap.current, in: snap), e.uid != current?.uid { setCurrentWithoutPlaying(e); endActivity() } else { finish() }
            return
        }
        guard let entry = entry(at: snap.current, in: snap) else { return finish() }
        if entry.uid == current?.uid && snap.repeat == .off {
            return finish()
        }
        if let p = preloaded, p.uid == entry.uid {
            adopt(p.item, entry: entry)
        } else {
            play(entry)
        }
    }

    /// AVQueuePlayer has moved on to the preloaded item by itself.
    private func adopt(_ item: AVPlayerItem, entry: QueueEntry) {
        token &+= 1
        items[ObjectIdentifier(item)] = (entry.uid, token)
        feeds[ObjectIdentifier(item)]?.prioritize()
        currentItem = item
        preloaded = nil
        current = entry
        retried = false
        position = 0
        duration = lengths[ObjectIdentifier(item)] ?? Double(entry.track.durationSecs ?? 0)
        status = player.timeControlStatus == .playing ? .playing : .buffering
        if player.currentItem !== item {
            // It hadn't advanced after all; make the item current.
            player.removeAllItems()
            player.insert(item, after: nil)
            start()
        }
        armWatchdog(token)
        record(entry.track)
        nowPlaying?.update()
        shape(item)
        applyGain()
        preloadNext()
        addMore()
        lookClosely()
    }

    private func finish() {
        player.pause()
        status = .paused
        position = 0
        resumeAt = 0
        pendingSeek = nil
        for item in player.items() { forget(item) }
        player.removeAllItems()
        currentItem = nil
        endActivity()
        nowPlaying?.update()
    }

    // MARK: - Failures and recovery

    private func itemFailed(_ item: AVPlayerItem, reason: String, network: Bool = false) {
        guard let info = items[ObjectIdentifier(item)] else { return }
        if let p = preloaded, p.item === item {
            // A bad preloaded link: drop it; it is looked up again when its turn comes.
            player.remove(item)
            forget(item)
            preloaded = nil
            return
        }
        guard info.token == token else { return }
        guard status.isActive else { return }
        if network && !net.online { return waitForNetwork(token) }
        if network && retried { return waitForNetwork(token) }
        recover(reason: reason)
    }

    /// The player itself only waits when a stream dries up; nothing would ever happen.
    private func feedLost(_ key: ObjectIdentifier) {
        guard let item = player.items().first(where: { ObjectIdentifier($0) == key }) else { return }
        if let id = current?.track.id, items[key]?.token == token { plainLoad.insert(id) }
        itemFailed(item, reason: "The stream was cut off.", network: true)
    }

    /// Look the link up again once and resume at the same place; then give up visibly.
    private func recover(reason: String) {
        guard let entry = current else { return }
        if !retried {
            retried = true
            play(entry, at: positionNow, refresh: true, isRetry: true)
        } else {
            fail(reason)
        }
    }

    private func handleFailure(_ error: Error, token t: UInt64) {
        guard let e = error as? CoreError else { return fail(error.localizedDescription) }
        if e.isCancelled { return }
        switch e {
        case .Unavailable(let reason):
            // Mark it, explain why, and skip to the next.
            if let c = current { unavailable.insert(c.track.id) }
            failStreak += 1
            if failStreak >= 3 { return stopAfterFailures() }
            status = .failed(reason)
            onError?("Skipped “\(current?.track.title ?? "")”: \(reason)")
            Task { [weak self] in
                try? await Task.sleep(for: .seconds(1.5))
                guard let self, t == self.token, case .failed = self.status else { return }
                self.next()
            }
        case .Offline, .Timeout:
            waitForNetwork(t)
        case .RateLimited(let secs):
            refused(secs, t, verification: false)
        case .Helper where e.needsVerification:
            refused(client.refusedFor(), t, verification: true)
        case .Helper(let detail) where Self.unreachable(detail):
            waitForNetwork(t)
        case .Helper:
            helperFailStreak += 1
            if helperFailStreak >= 3 {
                onBroken?("Playback is broken: stream lookups are failing for every song. Check for a yt-dlp update, or open the song in the browser.")
            }
            retried ? fail(e.message) : recover(reason: e.message)
        default:
            retried ? fail(e.message) : recover(reason: e.message)
        }
    }

    // MARK: - Waiting it out

    /// yt-dlp's words for a network that isn't there.
    private static func unreachable(_ s: String) -> Bool {
        ["Unable to connect", "Network is unreachable", "No address", "Failed to resolve", "Connection refused",
         "connection abort", "Connection reset", "timed out", "nodename nor servname"].contains { s.localizedCaseInsensitiveContains($0) }
    }

    /// The network dropped (a VPN reconnecting does that too). Try again soon, sooner when it changes.
    private func waitForNetwork(_ t: UInt64) {
        watchdog?.cancel()
        waitTask?.cancel()
        position = positionNow
        player.pause()
        waiting = .network
        status = .failed("Waiting for the network…")
        nowPlaying?.update()
        guard net.online else { return }
        let steps = [2, 4, 8, 15, 30]
        retry(after: steps[min(waitStep, steps.count - 1)], t)
        waitStep += 1
    }

    /// YouTube wants fewer requests, or proof of a person. Ask again by itself once the wait is
    /// over; meanwhile the next song saved on this Mac plays, which needs no asking.
    private func refused(_ secs: UInt64, _ t: UInt64, verification: Bool) {
        let wait = max(secs, 1) + 1
        let why = verification ? "YouTube wants to check you're a person." : "YouTube is limiting requests."
        if let saved = queue.entries.drop(while: { $0.uid != current?.uid }).dropFirst().first(where: { onDisk($0.track.id) != nil }) {
            onError?("\(why) Playing “\(saved.track.title)”, which is saved on this Mac.")
            return jump(saved.uid)
        }
        watchdog?.cancel()
        player.pause()
        waiting = .youtube
        status = .failed("\(why) Trying again in \(waitText(wait)).")
        nowPlaying?.update()
        retry(after: Int(clamping: wait), t)
    }

    private func retry(after secs: Int, _ t: UInt64) {
        waitTask?.cancel()
        waitTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(secs))
            guard let self, !Task.isCancelled, t == self.token, self.waiting != nil, let c = self.current else { return }
            guard self.net.online else { return }
            self.play(c, at: self.position, refresh: true, isRetry: true)
        }
    }

    /// Let active streams keep their buffer and wake waiting playback when a route returns.
    func networkChanged() {
        for feed in feeds.values { feed.networkChanged(online: net.online) }
        guard net.online, case .failed = status, let waiting, let c = current else { return }
        guard waiting == .network || client.refusedFor() == 0 else { return }
        waitStep = 0
        play(c, at: position, refresh: true, isRetry: true)
    }

    private func fail(_ reason: String) {
        watchdog?.cancel()
        player.pause()
        failStreak += 1
        if failStreak >= 3 { return stopAfterFailures() }
        status = .failed(reason)
        endActivity()
        nowPlaying?.update()
    }

    private func stopAfterFailures() {
        watchdog?.cancel()
        player.pause()
        status = .failed("Stopped: three tracks in a row couldn't play.")
        failStreak = 0
        endActivity()
        nowPlaying?.update()
    }

    func retry() {
        guard let c = current else { return }
        failStreak = 0
        play(c, at: position, refresh: true)
    }

    /// The phone's queue is now this Mac's: play it from where the phone is.
    func takeOver(at position: Double, running: Bool) {
        queue = client.queue()
        guard let e = entry(at: queue.current, in: queue) else { return }
        failStreak = 0
        play(e, at: position, since: running ? .now : nil)
    }

    /// `position` is refreshed four times a second; this is to the moment.
    var positionNow: Double {
        guard currentItem != nil, player.currentItem === currentItem, pendingSeek == nil else { return position }
        let s = player.currentTime().seconds
        return s.isFinite ? s : position
    }

    // MARK: - Transport

    func togglePlayPause() {
        switch status {
        case .failed:
            retry()
        case .playing, .buffering, .loading:
            pause()
        default:
            resume()
        }
    }

    func pause() {
        waitTask?.cancel()
        watchdog?.cancel()
        waiting = nil
        live = nil
        player.pause()
        if status == .loading {
            loadTask?.cancel()
            token &+= 1
            if let item = currentItem {
                forget(item)
                player.remove(item)
                currentItem = nil
            }
            pendingSeek = nil
        }
        status = .paused
        savePosition()
        endActivity()
        nowPlaying?.update()
    }

    func resume() {
        if let currentItem, currentItem.status != .failed, player.currentItem === currentItem, status == .paused {
            status = .buffering
            start()
            armWatchdog(token)
            return
        }
        if let c = current {
            play(c, at: resumeAt > 0 ? resumeAt : (position > 1 ? position : 0))
            resumeAt = 0
        } else if let first = queue.entries.first {
            jump(first.uid)
        }
    }

    func next() {
        let before = current?.uid
        let snap = client.apply(.next)
        queue = snap
        guard let e = entry(at: snap.current, in: snap) else { return }
        if e.uid == before && snap.entries.count > 1 && snap.repeat == .off {
            return finish()
        }
        play(e)
    }

    func previous() {
        if position > 3 {
            seek(to: 0)
            return
        }
        queue = client.apply(.previous)
        if let e = entry(at: queue.current, in: queue) { play(e) }
    }

    func seek(to seconds: Double) {
        position = seconds
        jumps &+= 1
        if currentItem == nil {
            if status == .loading { pendingSeek = seconds }
            resumeAt = seconds
            return
        }
        if status == .loading, let currentItem {
            pendingSeek = seconds
            if currentItem.status == .readyToPlay { startAt(seconds, item: currentItem) }
            return
        }
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        savePosition()
        nowPlaying?.update()
    }

    func changeVolume(by delta: Float) {
        volume = min(1, max(0, volume + delta))
    }

    // MARK: - Queue

    private func entry(at index: UInt32?, in snap: QueueSnapshot) -> QueueEntry? {
        guard let i = index, Int(i) < snap.entries.count else { return nil }
        return snap.entries[Int(i)]
    }

    func play(tracks: [Track], startAt index: Int = 0) {
        let playable = tracks
        guard !playable.isEmpty else { return }
        queue = client.apply(.replace(tracks: playable, start: UInt32(index)))
        if let e = entry(at: queue.current, in: queue) { play(e) }
    }

    func shufflePlay(_ tracks: [Track]) {
        guard !tracks.isEmpty else { return }
        queue = client.apply(.setShuffle(on: false))
        queue = client.apply(.replace(tracks: tracks, start: UInt32(Int.random(in: 0..<tracks.count))))
        queue = client.apply(.setShuffle(on: true))
        if let e = entry(at: queue.current, in: queue) { play(e) }
    }

    func playNext(_ tracks: [Track]) {
        let wasEmpty = current == nil
        queue = client.apply(.playNext(tracks: tracks))
        if wasEmpty, let e = entry(at: queue.current, in: queue) { play(e) } else { refreshPreload() }
    }

    func addToQueue(_ tracks: [Track]) {
        let wasEmpty = current == nil
        queue = client.apply(.append(tracks: tracks))
        if wasEmpty, let e = entry(at: queue.current, in: queue) { play(e) } else { refreshPreload() }
    }

    func startRadio(from track: Track) {
        // Start the song at once; the rest of the radio arrives behind it.
        play(tracks: [track])
        moreTask?.cancel()
        moreSeed = track.id
        moreTask = Task { [weak self] in
            defer { if self?.moreSeed == track.id { self?.moreTask = nil } }
            guard let self else { return }
            do {
                let more = try await client.radio(track.id).filter { $0.id != track.id }
                guard self.current?.track.id == track.id else { return }
                self.queue = self.client.apply(.append(tracks: more))
                self.refreshPreload()
            } catch let e as CoreError where !e.isCancelled {
                self.onError?("Couldn't start the radio: \(e.message)")
            } catch {}
        }
    }

    func jump(_ uid: UInt64) {
        queue = client.apply(.jump(uid: uid))
        if let e = entry(at: queue.current, in: queue) { play(e) }
    }

    func remove(_ uid: UInt64) {
        let wasCurrent = uid == current?.uid
        queue = client.apply(.remove(uid: uid))
        if wasCurrent {
            if let e = entry(at: queue.current, in: queue) {
                status.isActive ? play(e) : setCurrentWithoutPlaying(e)
            } else {
                stop()
            }
        } else {
            refreshPreload()
        }
    }

    func move(from: Int, to: Int) {
        queue = client.apply(.move(from: UInt32(from), to: UInt32(to)))
        refreshPreload()
    }

    func clearQueue() {
        queue = client.apply(.clear)
        stop()
    }

    func toggleShuffle() {
        queue = client.apply(.setShuffle(on: !queue.shuffle))
        refreshPreload()
    }

    func cycleRepeat() {
        let next: RepeatMode = switch queue.repeat {
        case .off: .all
        case .all: .one
        case .one: .off
        }
        queue = client.apply(.setRepeat(mode: next))
        refreshPreload()
    }

    private func setCurrentWithoutPlaying(_ e: QueueEntry) {
        token &+= 1
        for item in player.items() { forget(item) }
        player.removeAllItems()
        currentItem = nil
        preloaded = nil
        current = e
        position = 0
        duration = Double(e.track.durationSecs ?? 0)
        status = .paused
        nowPlaying?.update()
    }

    private func stop() {
        waitTask?.cancel()
        waiting = nil
        token &+= 1
        loadTask?.cancel()
        preloadTask?.cancel()
        watchdog?.cancel()
        player.pause()
        for item in player.items() { forget(item) }
        player.removeAllItems()
        currentItem = nil
        preloaded = nil
        current = nil
        position = 0
        duration = 0
        status = .idle
        endActivity()
        nowPlaying?.update()
    }

    // MARK: - Likes

    func toggleLike() {
        if let c = current { likes.toggle(c.track) }
    }

    // MARK: - Sound

    /// Plays at the chosen speed. Every start goes through here.
    private func start() {
        rushing = false
        player.defaultRate = Float(prefs.speed)
        applyGain()
        player.play()
    }

    private func startAt(_ seconds: Double, item: AVPlayerItem) {
        pendingSeek = seconds
        let t = token
        item.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            Task { @MainActor [weak self] in
                guard let self, finished, self.token == t, self.status == .loading, self.pendingSeek == seconds else { return }
                self.pendingSeek = nil
                self.position = seconds
                self.start()
            }
        }
    }

    private func record(_ t: Track) { if prefs.keepHistory { client.recordPlay(t) } }

    private func applyPrefs(_ old: Prefs?, _ new: Prefs) {
        SoundBoard.shared.set(SoundShape(new))
        if old?.quality != new.quality { client.setSaver(new.quality == .saver) }
        guard let old else { return }
        if old.speed != new.speed {
            player.defaultRate = Float(new.speed)
            if status == .playing { player.rate = Float(new.speed) }
            jumps &+= 1
            nowPlaying?.update()
        }
        for item in player.items() { shape(item) }
        if old.autoplay != new.autoplay { addMore() }
        applyGain()
        lookClosely()
    }

    /// Puts the equalizer and its companions on a song, but only once something is turned on.
    private func shape(_ item: AVPlayerItem) {
        guard item.audioMix == nil, item.status == .readyToPlay, !SoundShape(prefs).isPlain else { return }
        Task {
            guard let track = try? await item.asset.loadTracks(withMediaType: .audio).first, item.audioMix == nil else { return }
            item.audioMix = SoundTap.mix(for: track)
        }
    }

    /// Volume for this moment: the fade between songs, times the sleep timer's fade.
    private func applyGain() {
        var g = sleepGain
        let fade = Double(prefs.fadeSecs)
        if fade > 0, duration > fade * 3, currentItem != nil {
            let at = positionNow
            g *= Float(min(1, max(0, min((duration - at) / fade, 0.05 + at / min(fade, 2)))))
        }
        let v = volume * g
        if player.volume != v { player.volume = v }
    }

    /// Fades and silences need more than four looks a second, but only while they matter.
    private func lookClosely() {
        guard prefs.fadeSecs > 0 || prefs.skipSilence else {
            closeLook?.cancel()
            closeLook = nil
            if rushing { rush(false) }
            return
        }
        guard closeLook == nil else { return }
        closeLook = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.status == .playing || self.status == .buffering else { break }
                self.applyGain()
                if prefs.skipSilence { self.rush(SoundBoard.shared.quietFor > 0.6 && self.status == .playing) }
                try? await Task.sleep(for: .milliseconds(40))
            }
            self?.closeLook = nil
        }
    }

    /// Hurry through silence, and slow down again when the music is back.
    private func rush(_ on: Bool) {
        guard rushing != on, player.rate > 0 else { return }
        rushing = on
        player.rate = on ? 5 : Float(prefs.speed)
    }

    // MARK: - Sleep timer

    /// Stop after some minutes, at the end of the song (0), or never (nil).
    func setSleep(minutes: Int?) {
        sleepTask?.cancel()
        sleepGain = 1
        applyGain()
        let was = sleep
        guard let minutes else {
            sleep = nil
            if was == .endOfSong, currentItem != nil { preloadNext() }
            return
        }
        if minutes == 0 {
            sleep = .endOfSong
            // Let the song end on its own instead of running into the next one.
            preloadTask?.cancel()
            if let p = preloaded {
                player.remove(p.item)
                forget(p.item)
                preloaded = nil
            }
            return
        }
        sleep = .at(Date(timeIntervalSinceNow: Double(minutes) * 60))
        if was == .endOfSong, currentItem != nil { preloadNext() }
        sleepTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(minutes * 60))
            guard !Task.isCancelled else { return }
            for i in stride(from: 40, through: 0, by: -1) {
                self?.sleepGain = Float(i) / 40
                self?.applyGain()
                try? await Task.sleep(for: .milliseconds(150))
                if Task.isCancelled { return }
            }
            self?.pause()
            self?.sleep = nil
            self?.sleepGain = 1
            self?.applyGain()
        }
    }

    // MARK: - Autoplay

    private var canExtend: Bool { prefs.autoplay && current != nil && queue.next == nil && queue.repeat == .off }

    /// The queue is about to run out: add songs like the last one.
    @discardableResult
    private func addMore() -> Task<Void, Never>? {
        guard canExtend, let seed = current?.track else { return nil }
        if let moreTask, moreSeed == seed.id { return moreTask }
        moreTask?.cancel()
        moreSeed = seed.id
        let task = Task { [weak self] in
            defer { if self?.moreSeed == seed.id { self?.moreTask = nil } }
            guard let self, let more = try? await self.client.radio(seed.id), self.current?.track.id == seed.id, self.canExtend else { return }
            let have = Set(self.queue.entries.map(\.track.id))
            let fresh = more.filter { !have.contains($0.id) }
            guard !fresh.isEmpty else { return }
            self.queue = self.client.apply(.append(tracks: fresh))
            self.refreshPreload()
        }
        moreTask = task
        return task
    }

    #if HUMSET_TEST
    /// Behaves as if the current song's lookup had failed this way.
    func simulate(_ e: CoreError) { handleFailure(e, token: token) }
    func simulateCut() { if let i = currentItem { feedLost(ObjectIdentifier(i)) } }
    var plainText: String { plainLoad.contains(current?.track.id ?? "") ? "plain" : "feed" }
    var waitingText: String { "\(String(describing: waiting)) step \(waitStep)" }
    var probe: String { "rate \(player.rate) vol \(player.volume) mix \(currentItem?.audioMix != nil) next \(preloaded != nil) \((currentItem?.asset as? AVURLAsset)?.url.scheme ?? "-")" }
    #endif

    /// Forward or back by the chosen number of seconds.
    func skip(by seconds: Double) {
        guard current != nil else { return }
        seek(to: min(max(0, positionNow + seconds), max(0, duration - 1)))
    }

    // MARK: - App Nap

    private func beginActivity() {
        guard activity == nil else { return }
        activity = ProcessInfo.processInfo.beginActivity(
            options: [.userInitiatedAllowingIdleSystemSleep], reason: "Playing music")
    }

    private func endActivity() {
        if let a = activity { ProcessInfo.processInfo.endActivity(a) }
        activity = nil
    }

    func willTerminate() {
        savePosition()
    }
}

/// Notices when what the sound comes out of goes away: headphones pulled out or switched off.
private final class OutputWatch {
    var lost: (() -> Void)?
    private var device = OutputWatch.now()

    init() {
        var a = Self.address
        AudioObjectAddPropertyListenerBlock(AudioObjectID(kAudioObjectSystemObject), &a, .main, Self.handler { [weak self] in self?.changed() })
    }

    private func changed() {
        let new = Self.now()
        guard new != device else { return }
        let gone = !Self.isAlive(device)
        device = new
        if gone { lost?() }
    }

    nonisolated private static func handler(_ f: @escaping @MainActor () -> Void) -> AudioObjectPropertyListenerBlock {
        { _, _ in MainActor.assumeIsolated { f() } }
    }

    private static var address: AudioObjectPropertyAddress {
        AudioObjectPropertyAddress(mSelector: kAudioHardwarePropertyDefaultOutputDevice, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
    }

    private static func now() -> AudioObjectID {
        var a = address, id = AudioObjectID(0), size = UInt32(MemoryLayout<AudioObjectID>.size)
        AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &a, 0, nil, &size, &id)
        return id
    }

    private static func isAlive(_ id: AudioObjectID) -> Bool {
        var a = AudioObjectPropertyAddress(mSelector: kAudioDevicePropertyDeviceIsAlive, mScope: kAudioObjectPropertyScopeGlobal, mElement: kAudioObjectPropertyElementMain)
        var alive: UInt32 = 0, size: UInt32 = 4
        return AudioObjectGetPropertyData(id, &a, 0, nil, &size, &alive) == noErr && alive != 0
    }
}
