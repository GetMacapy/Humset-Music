import CoreBridge
import SwiftUI

/// Up to four covers as one, for a playlist made here.
struct MosaicCover: View {
    let covers: [String]
    var size: CGFloat
    var radius: CGFloat = 12

    var body: some View {
        Group {
            if covers.count >= 4 {
                VStack(spacing: 0) {
                    HStack(spacing: 0) { tile(0); tile(1) }
                    HStack(spacing: 0) { tile(2); tile(3) }
                }
            } else {
                ArtworkView(url: covers.first, size: size, corner: 0)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: corner(radius), style: .continuous))
    }

    private func tile(_ i: Int) -> some View { ArtworkView(url: covers[i], size: size / 2, corner: 0) }
}

/// A playlist kept on this Mac.
struct LocalPlaylistView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let id: String

    var body: some View {
        if let p = model.playlists[id] {
            ScrollView {
                VStack(alignment: .leading, spacing: 30) {
                    HStack(alignment: .bottom, spacing: 28) {
                        MosaicCover(covers: p.covers, size: 232).shadow(color: .black.opacity(0.4), radius: 28, y: 16)
                        VStack(alignment: .leading, spacing: 10) {
                            Text("Playlist on this Mac").font(.system(size: 13, weight: .medium)).foregroundStyle(.ink2)
                            Text(p.name).font(.display(48)).foregroundStyle(.ink1).lineLimit(2).minimumScaleFactor(0.5)
                            Text(p.tracks.isEmpty ? "No songs yet" : "\(songs(p.tracks.count)), \(length(p.seconds))").font(.system(size: 13)).foregroundStyle(.ink2)
                            actions(p).padding(.top, 8)
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(.horizontal, pageInset)
                    .padding(.top, 28)
                    if p.tracks.isEmpty {
                        EmptyState(title: "Add the first song", message: "Drag songs onto this playlist in the sidebar, or right-click a song and choose Add to Playlist.") {
                            Button("Find songs") { model.selection = .search }.buttonStyle(GhostPill())
                        }
                        .frame(height: 240)
                    } else {
                        TrackList(tracks: p.tracks, playlist: id) { player.play(tracks: p.tracks, startAt: $0) }
                            .padding(.horizontal, pageInset - 12)
                    }
                }
                .padding(.bottom, 28)
            }
            .scrollContentBackground(.hidden)
            .searchAtTheEnd()
        } else {
            EmptyState(title: "This playlist is gone", message: "It was deleted.")
        }
    }

    private func actions(_ p: LocalPlaylist) -> some View {
        HStack(spacing: 10) {
            Button { player.play(tracks: p.tracks) } label: { Label("Play", systemImage: "play.fill") }
                .buttonStyle(PrimaryPill(tint: model.palette.accent.color, on: model.palette.onAccent)).disabled(p.tracks.isEmpty)
            Button { player.shufflePlay(p.tracks) } label: { Label("Shuffle", systemImage: "shuffle") }
                .buttonStyle(GhostPill()).disabled(p.tracks.isEmpty)
            DownloadPill(key: Downloads.localKey + p.id, tracks: p.tracks) { model.download(p) }
            Menu {
                Button("Rename…") { model.asking = .rename(p) }
                Button("Play Next") { player.playNext(p.tracks) }.disabled(p.tracks.isEmpty)
                Button("Add to Queue") { player.addToQueue(p.tracks) }.disabled(p.tracks.isEmpty)
                Button("Save Files to Music Folder") { model.downloads.add(p.tracks, copyTo: p.name) }.disabled(p.tracks.isEmpty)
                Divider()
                Button("Delete Playlist", role: .destructive) { model.deletePlaylist(p.id) }
            } label: { Image(systemName: "ellipsis").frame(height: 16) }
            .menuStyle(.button).buttonStyle(GhostPill()).menuIndicator(.hidden).fixedSize()
        }
    }

    private func length(_ s: Int) -> String {
        let m = max(1, s / 60)
        return m < 60 ? "\(m) min" : "\(m / 60) hr \(m % 60) min"
    }
}

/// Download, how far it has got, or that it's all here.
struct DownloadPill: View {
    @Environment(AppModel.self) private var model
    let key: String
    let tracks: [Track]
    let start: () -> Void

    var body: some View {
        let d = model.downloads
        let done = tracks.filter { d.mark($0.id) == .done }.count
        let moving = tracks.contains { d.mark($0.id) == .loading || d.mark($0.id) == .waiting }
        if moving {
            Button { d.cancel(tracks.map(\.id).filter { d.mark($0) != .done }) } label: {
                HStack(spacing: 8) { ProgressRing(value: Double(done) / Double(max(1, tracks.count)), size: 13); Text("\(done) of \(tracks.count)").monospacedDigit() }
            }
            .buttonStyle(GhostPill()).help("Stop downloading")
        } else if done == tracks.count, !tracks.isEmpty {
            Menu {
                Button("Remove Downloads", role: .destructive) { d.pack(key) == nil ? d.remove(tracks.map(\.id)) : d.removePack(key) }
            } label: { Label("Downloaded", systemImage: "checkmark.circle.fill") }
            .menuStyle(.button).buttonStyle(GhostPill()).menuIndicator(.hidden).fixedSize()
        } else {
            Button(action: start) { Label("Download", systemImage: "arrow.down.circle") }
                .buttonStyle(GhostPill()).disabled(tracks.isEmpty)
        }
    }
}

/// Liked songs without a sign-in: the ones liked here, waiting to go to YouTube.
struct LikedHere: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player

    var body: some View {
        let t = model.likes.unsent
        if t.isEmpty {
            EmptyState(title: "Songs you like show up here", message: "Click the heart on any song. Likes are kept on this Mac, and go to YouTube once you sign in.") {
                Button("Sign in…") { model.showSignIn = true }.buttonStyle(PrimaryPill(tint: model.palette.accent.color, on: model.palette.onAccent)).padding(.top, 6)
            }
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    SimpleHeader(title: "Liked songs", subtitle: "\(songs(t.count)) on this Mac", tracks: t)
                    HStack {
                        Text("Sign in to add these to YouTube and see the rest of your likes.").font(.system(size: 13)).foregroundStyle(.ink2)
                        Spacer()
                        Button("Sign in…") { model.showSignIn = true }.buttonStyle(GhostPill())
                    }
                    .padding(14)
                    .background(RoundedRectangle(cornerRadius: corner(14), style: .continuous).fill(.veil(0.06)))
                    .padding(.horizontal, pageInset)
                    TrackList(tracks: t) { player.play(tracks: t, startAt: $0) }.padding(.horizontal, pageInset - 12)
                }
                .padding(.bottom, 28)
            }
            .scrollContentBackground(.hidden)
            .searchAtTheEnd()
        }
    }
}

/// Everything kept for offline, and what is on its way.
struct DownloadsView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    @State private var clearing = false

    var body: some View {
        let d = model.downloads
        let all = d.newestFirst
        if all.isEmpty && d.queue.isEmpty && d.failed.isEmpty {
            EmptyState(title: "Nothing downloaded", message: "Download songs, albums and playlists to play them with no connection. Right-click one, or use the button on its page.")
                .searchAtTheEnd()
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    HStack(alignment: .lastTextBaseline) {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("Downloads").font(.display(40)).foregroundStyle(.ink1)
                            Text("\(songs(all.count)), \(d.bytes.formatted(.byteCount(style: .file)))").font(.system(size: 13)).foregroundStyle(.ink2)
                        }
                        Spacer()
                        if !all.isEmpty {
                            Button { player.play(tracks: all) } label: { Label("Play all", systemImage: "play.fill") }.buttonStyle(GhostPill())
                            Button { player.shufflePlay(all) } label: { Label("Shuffle", systemImage: "shuffle") }.buttonStyle(GhostPill())
                            Menu {
                                Button("Show Music Folder") { try? FileManager.default.createDirectory(at: Places.music, withIntermediateDirectories: true); NSWorkspace.shared.open(Places.music) }
                                Divider()
                                Button("Remove All Downloads…", role: .destructive) { clearing = true }
                            } label: { Image(systemName: "ellipsis").frame(height: 16) }
                            .menuStyle(.button).buttonStyle(GhostPill()).menuIndicator(.hidden).fixedSize()
                        }
                    }
                    .padding(.horizontal, pageInset).padding(.top, 28)

                    if !d.queue.isEmpty { progress }
                    if !d.failed.isEmpty { failures }

                    if !d.packs.isEmpty {
                        VStack(alignment: .leading, spacing: 14) {
                            ShelfHeading(title: "Albums and playlists")
                            ScrollView(.horizontal, showsIndicators: false) {
                                LazyHStack(alignment: .top, spacing: 22) { ForEach(d.packs) { PackCard(pack: $0) } }
                                    .padding(.horizontal, pageInset).padding(.bottom, 14)
                            }
                            .scrollClipDisabled()
                        }
                    }
                    if !all.isEmpty {
                        VStack(alignment: .leading, spacing: 10) {
                            ShelfHeading(title: "Songs")
                            TrackList(tracks: all) { player.play(tracks: all, startAt: $0) }.padding(.horizontal, pageInset - 12)
                        }
                    }
                }
                .padding(.bottom, 28)
            }
            .scrollContentBackground(.hidden)
            .searchAtTheEnd()
            .confirmationDialog("Remove all \(songs(all.count)) from this Mac?", isPresented: $clearing) {
                Button("Remove Downloads", role: .destructive) { d.remove(all.map(\.id)) }
            } message: { Text("Copies in your Music folder stay. You can download the songs again.") }
        }
    }

    private var progress: some View {
        let d = model.downloads
        return HStack(spacing: 14) {
            ArtworkView(url: (d.current ?? d.queue.first?.track.track)?.thumbnail, size: 48, corner: 7)
            VStack(alignment: .leading, spacing: 6) {
                Text(d.current?.title ?? d.queue.first?.track.title ?? "").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                ProgressView(value: d.hold == nil ? d.progress : 0).tint(model.palette.accent.color)
                Text(d.hold?.text ?? "Song \(d.finished + 1) of \(d.finished + d.queue.count)").font(.system(size: 12)).foregroundStyle(.ink2)
            }
            Button(d.hold == nil ? "Pause" : "Resume") { d.hold == nil ? d.pause() : d.resume() }.buttonStyle(GhostPill())
            Button("Cancel all") { d.cancel(d.queue.map(\.track.id)) }.buttonStyle(GhostPill())
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: corner(16), style: .continuous).fill(.veil(0.06)))
        .padding(.horizontal, pageInset)
    }

    private var failures: some View {
        let d = model.downloads
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("\(songs(d.failed.count)) couldn't be downloaded").font(.system(size: 13.5, weight: .semibold)).foregroundStyle(.ink1)
                Spacer()
                Button("Try again") { d.retry() }.buttonStyle(GhostPill())
                Button("Dismiss") { d.cancel(d.failed.map(\.want.track.id)) }.buttonStyle(GhostPill())
            }
            ForEach(d.failed.prefix(4), id: \.want.track.id) { f in
                Text("\(f.want.track.title): \(f.reason)").font(.system(size: 12)).foregroundStyle(.ink2).lineLimit(1)
            }
        }
        .padding(14)
        .background(RoundedRectangle(cornerRadius: corner(16), style: .continuous).fill(.veil(0.06)))
        .padding(.horizontal, pageInset)
    }
}

private struct PackCard: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let pack: Downloads.Pack
    @State private var hover = false

    var body: some View {
        let d = model.downloads
        let done = pack.ids.filter { d.saved[$0] != nil }.count
        VStack(alignment: .leading, spacing: 8) {
            ZStack(alignment: .bottomTrailing) {
                ArtworkView(url: pack.thumb, size: 150, corner: 10).shadow(color: .black.opacity(0.3), radius: 12, y: 6)
                if hover {
                    Image(systemName: "play.fill").font(.system(size: 15)).foregroundStyle(model.palette.onAccent)
                        .frame(width: 40, height: 40).background(Circle().fill(model.palette.accent.color)).padding(9)
                }
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(pack.title).font(.system(size: 13, weight: .semibold)).foregroundStyle(.ink1).lineLimit(1)
                Text(done == pack.ids.count ? songs(done) : "\(done) of \(pack.ids.count) songs").font(.system(size: 12)).foregroundStyle(.ink2)
            }
            .frame(width: 150, alignment: .leading)
        }
        .contentShape(Rectangle())
        .onTapGesture { play() }
        .modifier(CardLift(on: hover))
        .onHover { hover = $0 }
        .contextMenu {
            Button("Play", action: play)
            Button("Shuffle") { player.shufflePlay(d.tracks(pack)) }
            if let r = page { Button("Open") { model.open(.page(r)) } }
            Divider()
            Button("Remove Download", role: .destructive) { d.removePack(pack.key) }
        }
    }

    private func play() { player.play(tracks: model.downloads.tracks(pack)) }

    private var page: PageId? {
        let parts = pack.key.split(separator: ":", maxSplits: 1).map(String.init)
        guard parts.count == 2 else { return nil }
        return parts[0] == "album" ? .album(id: parts[1]) : parts[0] == "playlist" ? .playlist(id: parts[1]) : nil
    }
}
