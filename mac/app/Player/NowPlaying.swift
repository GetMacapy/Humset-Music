import AppKit
import CoreBridge
import MediaPlayer

/// Now Playing in Control Center, and the media keys, which macOS routes through
/// the remote command center to the app that is playing.
final class NowPlaying {
    private weak var player: PlayerController?
    private var artworkFor: String?
    private var artwork: MPMediaItemArtwork?

    init(player: PlayerController) {
        self.player = player
        let c = MPRemoteCommandCenter.shared()
        // Handlers may arrive off the main thread; act on the main actor.
        on(c.playCommand) { $0.resume() }
        on(c.pauseCommand) { $0.pause() }
        on(c.togglePlayPauseCommand) { $0.togglePlayPause() }
        on(c.nextTrackCommand) { $0.next() }
        on(c.previousTrackCommand) { $0.previous() }
        c.changePlaybackPositionCommand.addTarget(handler: Self.seekHandler { [weak self] t in self?.player?.seek(to: t) })
        c.likeCommand.isEnabled = false
        c.skipForwardCommand.isEnabled = false
        c.skipBackwardCommand.isEnabled = false
    }

    func update() {
        let center = MPNowPlayingInfoCenter.default()
        guard let p = player, let entry = p.current else {
            center.nowPlayingInfo = nil
            center.playbackState = .stopped
            return
        }
        let t = entry.track
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: t.title,
            MPMediaItemPropertyArtist: t.artistLine,
            MPMediaItemPropertyPlaybackDuration: p.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: p.position,
            MPNowPlayingInfoPropertyPlaybackRate: p.status == .playing ? prefs.speed : 0.0,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        if let album = t.album?.name { info[MPMediaItemPropertyAlbumTitle] = album }
        if artworkFor == t.id, let art = artwork {
            info[MPMediaItemPropertyArtwork] = art
        } else if let url = t.thumbnail {
            artworkFor = t.id
            artwork = nil
            Task { [weak self] in
                guard let image = await Artwork.shared.image(url, pixels: 600) else { return }
                guard let self, self.artworkFor == t.id else { return }
                self.artwork = Self.makeArtwork(image)
                self.update()
            }
        }
        center.nowPlayingInfo = info
        center.playbackState = switch p.status {
        case .playing, .buffering, .loading: .playing
        case .paused, .failed: .paused
        case .idle: .stopped
        }
    }

    private func on(_ cmd: MPRemoteCommand, _ action: @escaping @MainActor (PlayerController) -> Void) {
        cmd.addTarget(handler: Self.handler { [weak self] in
            if let p = self?.player { action(p) }
        })
    }

    nonisolated private static func handler(_ body: @escaping @MainActor () -> Void)
        -> @Sendable (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus {
        let box = UncheckedBox(body)
        return { _ in
            DispatchQueue.main.async { MainActor.assumeIsolated { box.value() } }
            return .success
        }
    }

    nonisolated private static func seekHandler(_ body: @escaping @MainActor (Double) -> Void)
        -> @Sendable (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus {
        let box = UncheckedBox(body)
        return { e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            let t = e.positionTime
            DispatchQueue.main.async { MainActor.assumeIsolated { box.value(t) } }
            return .success
        }
    }

    /// MediaPlayer asks for artwork on its own queue, so the closure must not be main-actor.
    nonisolated private static func makeArtwork(_ image: NSImage) -> MPMediaItemArtwork {
        let box = UncheckedBox(image)
        return MPMediaItemArtwork(boundsSize: image.size) { _ in box.value }
    }
}

nonisolated private final class UncheckedBox<T>: @unchecked Sendable {
    let value: T
    init(_ v: T) { value = v }
}
