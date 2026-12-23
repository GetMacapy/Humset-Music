import CoreBridge
import Foundation
import Observation
import os

private let log = Logger(subsystem: "local.humset.app", category: "bridge")

/// The live link with the phone: what it plays, control over it, and moving the music
/// from one device to the other.
///
/// A move never interrupts the music. The device that has it keeps playing until the
/// other one has started, and simply carries on if the other one can't.
@Observable
final class Bridge {
    struct Phone: Identifiable, Equatable {
        let id: String
        var name: String
        var state: LinkState?
        fileprivate var serial: UInt64 = 0
        fileprivate var heard = ContinuousClock.now

        var isActive: Bool {
            switch state?.status {
            case .playing, .buffering, .loading: true
            default: false
            }
        }

        /// Where the song is now. The phone only reports changes; the seconds are counted here.
        var position: Double {
            guard let s = state else { return 0 }
            guard s.status == .playing else { return s.positionSecs }
            let p = s.positionSecs + (ContinuousClock.now - heard) / .seconds(1)
            return s.durationSecs > 0 ? min(p, s.durationSecs) : p
        }
    }

    enum Device: Hashable { case mac, phone(String) }

    /// Phones connected right now.
    private(set) var phones: [Phone] = []
    /// The device the menu bar shows and controls: whichever started playing last.
    var shown: Device = .mac
    /// Where music is being moved to, until it has arrived.
    private(set) var movingTo: Device?
    /// Why a move didn't work.
    var notice: String?

    @ObservationIgnored private let client: CoreClient
    @ObservationIgnored private let player: PlayerController
    @ObservationIgnored private let ears = Ears()
    @ObservationIgnored private var moveLimit: Task<Void, Never>?
    @ObservationIgnored private var macWasActive = false

    init(client: CoreClient, player: PlayerController) {
        self.client = client
        self.player = player
        ears.bridge = self
        client.listen(ears)
        tellPhone()
    }

    var shownPhone: Phone? {
        if case .phone(let id) = shown { return phones.first { $0.id == id } }
        return nil
    }

    // MARK: - Telling the phone what plays here

    /// Sends this Mac's state now and again after every change to it.
    private func tellPhone() {
        let state = withObservationTracking {
            _ = player.jumps
            return LinkState(track: player.current?.track, status: player.status.link, message: player.status.reason,
                             positionSecs: 0, durationSecs: player.duration, volume: Double(player.volume))
        } onChange: { [weak self] in
            DispatchQueue.main.async { MainActor.assumeIsolated { self?.tellPhone() } }
        }
        var now = state
        now.positionSecs = player.positionNow
        client.publish(now)
        macChanged()
    }

    private func macChanged() {
        let active = player.status.isActive
        if active, !macWasActive { shown = .mac }
        // This Mac stopped while a phone plays on: show that one.
        if !active, macWasActive, shown == .mac, let p = phones.first(where: \.isActive) { shown = .phone(p.id) }
        macWasActive = active
        guard movingTo == .mac else { return }
        switch player.status {
        case .playing:
            endMove()
        case .failed(let reason):
            endMove()
            notice = "This Mac couldn't play it. \(reason)"
            // The phone is still playing; don't skip ahead here at the same time.
            player.pause()
        default: break
        }
    }

    // MARK: - Control

    func send(_ c: LinkCommand, to id: String) {
        if !client.command(c, to: id) { notice = "The phone isn't connected any more." }
    }

    /// Play or pause on whichever device the menu bar shows.
    func toggleShown() {
        if let p = shownPhone { send(p.isActive ? .pause : .play, to: p.id) } else { player.togglePlayPause() }
    }

    // MARK: - Moving the music

    /// The panel is open, so a move is likely: have the phone's song ready to start here.
    func getReady() {
        guard !player.status.isActive, let t = (shownPhone ?? phones.first(where: \.isActive))?.state?.track else { return }
        client.prepare([t.id])
    }

    func playHere(from id: String) {
        guard client.ask(id) else { return lost() }
        startMove(to: .mac)
    }

    func play(on id: String) {
        guard offer(to: id) else { return lost() }
        startMove(to: .phone(id))
    }

    private func offer(to id: String) -> Bool {
        (try? client.handOver(to: id, position: player.positionNow, running: player.status == .playing)) != nil
    }

    private func lost() { notice = "The phone isn't connected any more." }

    private func startMove(to d: Device) {
        notice = nil
        movingTo = d
        moveLimit?.cancel()
        moveLimit = Task { [weak self] in
            try? await Task.sleep(for: .seconds(45))
            guard let self, !Task.isCancelled, self.movingTo == d else { return }
            self.movingTo = nil
            self.notice = "That took too long, so the music stayed where it was."
        }
    }

    private func endMove() {
        moveLimit?.cancel()
        movingTo = nil
    }

    // MARK: - From the phone

    fileprivate func heard(_ peers: [LinkPeer]) {
        phones = peers.map { p in
            let old = phones.first { $0.id == p.id }
            if let old, old.serial == p.serial { return old }
            let new = Phone(id: p.id, name: p.name, state: p.state, serial: p.serial)
            if new.isActive, old?.isActive != true { shown = .phone(p.id) }
            if !new.isActive, old?.isActive == true, shown == .phone(p.id), player.status.isActive { shown = .mac }
            return new
        }
        if case .phone = shown, shownPhone == nil { shown = .mac }
        if case .phone(let id) = movingTo, !phones.contains(where: { $0.id == id }) {
            endMove()
            lost()
        }
    }

    fileprivate func obey(_ c: LinkCommand) {
        log.info("the phone asks: \(String(describing: c), privacy: .public)")
        switch c {
        case .play: player.resume()
        case .pause: player.pause()
        case .next: player.next()
        case .previous: player.previous()
        case .seek(let secs): player.seek(to: max(0, secs))
        case .setVolume(let level): player.volume = Float(min(max(level, 0), 1))
        }
    }

    fileprivate func give(_ id: String) { _ = offer(to: id) }

    fileprivate func take(at position: Double, running: Bool) {
        startMove(to: .mac)
        player.takeOver(at: position, running: running)
    }

    fileprivate func taken(_ id: String) {
        log.info("the phone has started what was moved to it")
        endMove()
        if player.status.isActive { player.pause() }
        shown = .phone(id)
    }

    fileprivate func refused(_ id: String, _ reason: String) {
        endMove()
        notice = "\(phones.first { $0.id == id }?.name ?? "The phone") couldn't play it. \(reason)"
    }
}

/// Hears the core on its own threads and passes everything on, in order, to the main one.
nonisolated private final class Ears: LinkListener, @unchecked Sendable {
    weak var bridge: Bridge?

    private func pass(_ body: @escaping @MainActor @Sendable (Bridge) -> Void) {
        DispatchQueue.main.async { MainActor.assumeIsolated { if let b = self.bridge { body(b) } } }
    }

    func peers(peers: [LinkPeer]) { pass { $0.heard(peers) } }
    func command(command: LinkCommand) { pass { $0.obey(command) } }
    func give(to: String) { pass { $0.give(to) } }
    func take(from: String, positionSecs: Double, running: Bool) { pass { $0.take(at: positionSecs, running: running) } }
    func taken(by: String) { pass { $0.taken(by) } }
    func refused(by: String, reason: String) { pass { $0.refused(by, reason) } }
}

extension PlayerController.Status {
    var link: LinkStatus {
        switch self {
        case .idle: .idle
        case .loading: .loading
        case .playing: .playing
        case .paused: .paused
        case .buffering: .buffering
        case .failed: .failed
        }
    }

    var reason: String? {
        if case .failed(let r) = self { return r }
        return nil
    }
}
