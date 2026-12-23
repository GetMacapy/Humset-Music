import CoreBridge
import SwiftUI

/// Moods, genres and recent searches before you type; completions and results as you do.
/// Results come 150 ms after the last keystroke, and a new search cancels the last.
struct SearchView: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    @State private var filter: SearchFilter = .all
    @State private var result: SearchPage?
    @State private var suggestions: Suggestions?
    @State private var error: String?
    @State private var loading = false
    @State private var attempt = 0

    private struct Key: Equatable { var query: String; var filter: SearchFilter; var attempt: Int }

    private var trimmed: String { model.query.trimmingCharacters(in: .whitespaces) }

    var body: some View {
        Group {
            if trimmed.isEmpty {
                BrowseView()
            } else if let result, result.query == trimmed, result.filter == filter {
                // Only ever show results for the query in the field.
                results(result)
            } else if let error, !loading {
                ErrorView(message: error) { attempt += 1 }
            } else if loading {
                LoadingView()
            } else {
                EmptyState(title: "No results", message: "Nothing matched “\(trimmed)”. Check the spelling, or try fewer words.")
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if !trimmed.isEmpty {
                VStack(alignment: .leading, spacing: 10) {
                    chips
                    completions
                }
                .padding(.vertical, 12)
            }
        }
        .searchAtTheEnd()
        .task(id: Key(query: model.query, filter: filter, attempt: attempt)) {
            let q = trimmed
            guard !q.isEmpty else { result = nil; return }
            try? await Task.sleep(for: .milliseconds(150))
            guard !Task.isCancelled else { return }
            loading = true
            defer { if !Task.isCancelled { loading = false } }
            do {
                let r = try await model.client.search(q, filter: filter)
                guard !Task.isCancelled else { return }
                result = r
                error = nil
            } catch let e as CoreError {
                if e.isCancelled { return }
                result = nil
                error = e.message
            } catch {}
        }
        .task(id: model.query) {
            let q = trimmed
            guard !q.isEmpty else { suggestions = nil; return }
            try? await Task.sleep(for: .milliseconds(60))
            guard !Task.isCancelled else { return }
            if let s = try? await model.client.suggest(q), !Task.isCancelled { suggestions = s }
        }
    }

    private var chips: some View {
        HStack(spacing: 8) {
            ForEach([(SearchFilter.all, "All"), (.songs, "Songs"), (.albums, "Albums"), (.artists, "Artists"), (.playlists, "Playlists")],
                    id: \.0) { f, label in
                Button(label) { withAnimation(.spring(duration: 0.3)) { filter = f } }
                    .buttonStyle(Chip(on: filter == f, tint: model.palette.accent.color, onTint: model.palette.onAccent))
            }
            Spacer()
            if loading && result != nil { ProgressView().controlSize(.small) }
        }
        .padding(.horizontal, pageInset)
    }

    /// Finished phrases for what's typed so far: the typed part quiet, the rest bold.
    @ViewBuilder private var completions: some View {
        let typed = trimmed.lowercased()
        let list = (suggestions?.completions ?? []).filter { $0.lowercased() != typed }.prefix(6)
        if !list.isEmpty {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 6) {
                    ForEach(Array(list), id: \.self) { c in
                        Button {
                            model.query = c
                            model.finishSearch()
                        } label: {
                            HStack(spacing: 0) {
                                if c.lowercased().hasPrefix(typed) {
                                    Text(String(c.prefix(typed.count))).foregroundStyle(.ink3)
                                    Text(String(c.dropFirst(typed.count))).foregroundStyle(.ink1)
                                } else {
                                    Text(c).foregroundStyle(.ink1)
                                }
                            }
                            .font(.system(size: 13, weight: .semibold))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Capsule().strokeBorder(.veil(0.16)))
                            .contentShape(Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, pageInset)
            }
            .transition(.opacity)
        }
    }

    @ViewBuilder
    private func results(_ r: SearchPage) -> some View {
        if r.shelves.isEmpty {
            EmptyState(title: "No results", message: "Nothing matched “\(r.query)”. Check the spelling, or try fewer words.")
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: 34) {
                    ForEach(Array(r.shelves.enumerated()), id: \.offset) { _, shelf in
                        shelfView(shelf, filtered: r.filter != .all)
                    }
                    if r.fromCache {
                        Text("Saved results; YouTube couldn't be reached.")
                            .font(.system(size: 11.5)).foregroundStyle(.ink3).padding(.horizontal, pageInset)
                    }
                }
                .padding(.top, 8)
                .padding(.bottom, 28)
            }
            .scrollContentBackground(.hidden)
        }
    }

    @ViewBuilder
    private func shelfView(_ shelf: Shelf, filtered: Bool) -> some View {
        let songs = shelf.items.compactMap(\.track)
        switch shelf.style {
        case .top:
            TopResult(shelf: shelf)
        case .carousel:
            CarouselShelf(shelf: shelf)
        case .list where songs.count == shelf.items.count:
            VStack(alignment: .leading, spacing: 10) {
                if !filtered { ShelfHeading(title: shelf.title) }
                TrackList(tracks: songs, numbered: false) { i in
                    model.rememberSearch()
                    player.startRadio(from: songs[i])
                }
                .padding(.horizontal, pageInset - 12)
            }
        case .list:
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 176, maximum: 200), spacing: 22, alignment: .top)],
                      alignment: .leading, spacing: 26) {
                ForEach(shelf.items, id: \.id) { ItemCard(item: $0) }
            }
            .padding(.horizontal, pageInset)
        }
    }
}

// MARK: - Before typing

/// Recent searches, then a wall of mood and genre tiles in YouTube Music's own colors.
private struct BrowseView: View {
    @Environment(AppModel.self) private var model
    @State private var groups: [MoodGroup]?
    @State private var error: String?
    @State private var shown = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 30) {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Pick a mood,\nor type anything.")
                        .font(.display(44, weight: .heavy))
                        .foregroundStyle(.ink1)
                    Text("Songs, albums, artists and playlists, or paste a YouTube link. Press ⌘F to search from anywhere.")
                        .font(.system(size: 13.5)).foregroundStyle(.ink2)
                }
                .padding(.horizontal, pageInset)
                .padding(.top, 8)

                if !model.recentSearches.isEmpty { recents }

                if let groups {
                    ForEach(Array(groups.enumerated()), id: \.offset) { gi, g in
                        VStack(alignment: .leading, spacing: 14) {
                            ShelfHeading(title: g.title)
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 172, maximum: 240), spacing: 14)], spacing: 14) {
                                ForEach(Array(g.moods.enumerated()), id: \.offset) { i, m in
                                    let order = min(gi * 12 + i, 30)
                                    MoodTile(mood: m)
                                        .opacity(shown || reduceMotion ? 1 : 0)
                                        .scaleEffect(shown || reduceMotion ? 1 : 0.85)
                                        .animation(.spring(response: 0.5, dampingFraction: 0.7).delay(Double(order) * 0.018),
                                                   value: shown)
                                }
                            }
                            .padding(.horizontal, pageInset)
                        }
                    }
                } else if let error {
                    ErrorView(message: error) { Task { await load() } }.frame(height: 220)
                } else {
                    ProgressView().frame(maxWidth: .infinity).padding(40)
                }
            }
            .padding(.bottom, 28)
        }
        .scrollContentBackground(.hidden)
        .task { await load() }
    }

    private func load() async {
        error = nil
        do {
            let g = try await model.client.moods()
            groups = g
            model.rememberMoods(g)
            try? await Task.sleep(for: .milliseconds(30))
            shown = true
        } catch let e as CoreError {
            if !e.isCancelled { error = e.message }
        } catch {}
    }

    private var recents: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                ShelfHeading(title: "Recent searches")
                Spacer()
                Button("Clear") { withAnimation { model.clearRecentSearches() } }
                    .buttonStyle(.plain)
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.ink3)
                    .padding(.trailing, pageInset)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(model.recentSearches, id: \.self) { q in
                        Button { model.query = q; model.finishSearch() } label: {
                            Label(q, systemImage: "clock.arrow.circlepath")
                                .font(.system(size: 13, weight: .semibold))
                                .foregroundStyle(.ink1)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(Capsule().fill(.veil(0.1)))
                                .contentShape(Capsule())
                        }
                        .buttonStyle(.plain)
                        .contextMenu { Button("Remove") { model.forgetSearch(q) } }
                    }
                }
                .padding(.horizontal, pageInset)
            }
        }
    }
}

/// A colored tile with the mood's name and a big tilted glyph bleeding off its corner:
/// a word in the language's own script for language genres, a symbol for the rest.
private struct MoodTile: View {
    @Environment(AppModel.self) private var model
    let mood: Mood
    @State private var hover = false

    var body: some View {
        let rgb = Palette.RGB(hex: mood.color & 0xFFFFFF)
        let ink: Color = rgb.luminance > 0.55 ? .black.opacity(0.82) : .white
        Button {
            model.open(.page(.category(params: mood.params, title: mood.title)))
        } label: {
            ZStack(alignment: .topLeading) {
                LinearGradient(colors: [rgb.color, rgb.shaded(0.72).color], startPoint: .topLeading, endPoint: .bottomTrailing)
                glyph
                    .foregroundStyle(ink.opacity(0.28))
                    .rotationEffect(.degrees(hover ? 4 : 16))
                    .offset(x: hover ? -4 : 0, y: hover ? -6 : 0)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .offset(x: 14, y: 18)
                Text(mood.title)
                    .font(.display(18, weight: .heavy))
                    .foregroundStyle(ink)
                    .lineLimit(2)
                    .padding(14)
            }
            .frame(height: 100)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .shadow(color: rgb.color.opacity(hover ? 0.45 : 0), radius: 18, y: 8)
            .scaleEffect(hover ? 1.035 : 1)
            .rotationEffect(.degrees(hover ? -1 : 0))
            .contentShape(RoundedRectangle(cornerRadius: 16))
        }
        .buttonStyle(PressDown())
        .onHover { h in withAnimation(.spring(response: 0.32, dampingFraction: 0.55)) { hover = h } }
    }

    @ViewBuilder private var glyph: some View {
        if let letters = Self.letters[mood.title] {
            Text(letters).font(.system(size: 76, weight: .black))
        } else {
            Image(systemName: Self.symbols[mood.title] ?? "music.note").font(.system(size: 64, weight: .bold))
        }
    }

    /// Language genres get a word in their own script.
    static let letters: [String: String] = [
        "Punjabi": "ਪੰ", "Hindi": "हि", "Haryanvi": "ह", "Bhojpuri": "भो", "Marathi": "म", "Bengali": "বা",
        "Gujarati": "ગુ", "Tamil": "த", "Telugu": "తె", "Kannada": "ಕ", "Malayalam": "മ", "Arabic": "ع",
        "J-Pop": "あ", "K-Pop": "한",
    ]

    static let symbols: [String: String] = [
        "Chill": "cloud.fill", "Commute": "car.fill", "Energize": "bolt.fill", "Feel good": "sun.max.fill",
        "Focus": "scope", "Gaming": "gamecontroller.fill", "Party": "party.popper.fill", "Romance": "heart.fill",
        "Sad": "cloud.rain.fill", "Sleep": "moon.zzz.fill", "Workout": "figure.run",
        "Hip-hop": "music.mic", "Desi hip-hop": "music.mic", "Rock": "guitars.fill", "Metal": "bolt.horizontal.fill",
        "Classical": "pianokeys", "Hindustani classical": "pianokeys", "Carnatic classical": "pianokeys",
        "Jazz": "music.quarternote.3", "Dance & electronic": "waveform", "Folk & acoustic": "guitars",
        "Country & Americana": "music.note.house.fill", "Pop": "sparkles", "Indian pop": "sparkles",
        "R&B & soul": "music.note", "Reggae & caribbean": "sun.horizon.fill", "Latin": "flame.fill",
        "African": "globe.europe.africa.fill", "Decades": "clock.arrow.circlepath",
        "Family": "figure.2.and.child.holdinghands", "Indie & alternative": "headphones", "Indian indie": "headphones",
    ]
}

private struct PressDown: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.96 : 1)
            .animation(.spring(response: 0.2, dampingFraction: 0.6), value: configuration.isPressed)
    }
}

// MARK: - Results

/// The best match, large, washed in its own cover's colors, with the songs YouTube groups under it.
private struct TopResult: View {
    @Environment(AppModel.self) private var model
    @Environment(PlayerController.self) private var player
    let shelf: Shelf
    @State private var raw: Palette?
    @State private var hover = false
    private var tint: Palette? { raw.map { PrefStore.shared.lit($0) } }

    var body: some View {
        let main = shelf.items.first
        let songs = shelf.items.dropFirst().compactMap(\.track)
        let url = main?.track?.thumbnail ?? main?.summary?.thumbnail
        HStack(alignment: .top, spacing: 28) {
            if let main {
                Button {
                    model.rememberSearch()
                    if let t = main.track { player.startRadio(from: t) } else if let r = main.route { model.open(r) }
                } label: {
                    VStack(alignment: .leading, spacing: 16) {
                        ArtworkView(url: url, size: 112, corner: 10, circle: main.isArtist)
                            .shadow(color: .black.opacity(0.45), radius: 18, y: 10)
                            .rotationEffect(.degrees(hover ? -3 : 0))
                        VStack(alignment: .leading, spacing: 6) {
                            Text(main.track?.title ?? main.summary?.title ?? "")
                                .font(.display(30)).foregroundStyle(.ink1).lineLimit(2).minimumScaleFactor(0.6)
                            Text(kind(main) + " · " + (main.track?.artistLine ?? main.summary?.subtitle ?? ""))
                                .font(.system(size: 13)).foregroundStyle(.ink2).lineLimit(1)
                        }
                    }
                    .padding(22)
                    .frame(width: 400, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: 20, style: .continuous)
                            .fill(LinearGradient(colors: [(tint?.accent.color ?? .ink1).opacity(PrefStore.shared.look.dark ? 0.38 : 0.2),
                                                          (tint?.base.color ?? PrefStore.shared.look.sheet.color).opacity(0.55)],
                                                 startPoint: .topLeading, endPoint: .bottomTrailing))
                    )
                    .overlay(alignment: .bottomTrailing) {
                        Image(systemName: main.isArtist ? "arrow.right" : "play.fill")
                            .font(.system(size: 17, weight: .bold))
                            .foregroundStyle(tint?.onAccent ?? .onInk)
                            .frame(width: 48, height: 48)
                            .background(Circle().fill(tint?.accent.color ?? .ink1))
                            .shadow(color: .black.opacity(0.35), radius: 8, y: 4)
                            .padding(18)
                            .scaleEffect(hover ? 1 : 0.6)
                            .opacity(hover ? 1 : 0)
                    }
                    .scaleEffect(hover ? 1.015 : 1)
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressDown())
                .onHover { h in withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) { hover = h } }
                .task(id: url) {
                    guard let url else { return }
                    let p = await Artwork.shared.palette(url)
                    withAnimation(.easeInOut(duration: 0.5)) { raw = p }
                }
            }
            if !songs.isEmpty {
                TrackList(tracks: Array(songs.prefix(4)), numbered: false, showAlbum: false) { i in
                    model.rememberSearch()
                    player.startRadio(from: songs[i])
                }
            }
        }
        .padding(.horizontal, pageInset)
    }

    private func kind(_ i: Item) -> String {
        switch i {
        case .song: "Song"
        case .album: "Album"
        case .artist: "Artist"
        case .playlist: "Playlist"
        }
    }
}

private struct Chip: ButtonStyle {
    var on: Bool
    var tint: Color
    var onTint: Color
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12.5, weight: .semibold))
            .foregroundStyle(on ? onTint : .ink1)
            .padding(.horizontal, 14)
            .padding(.vertical, 7)
            .background(Capsule().fill(on ? AnyShapeStyle(tint) : AnyShapeStyle(Color.veil(0.1))))
            .scaleEffect(configuration.isPressed ? 0.94 : 1)
            .contentShape(Capsule())
    }
}
