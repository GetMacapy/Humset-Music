import CoreBridge
import SwiftUI
import UniformTypeIdentifiers

enum SettingsPage: String, CaseIterable, Identifiable {
    case appearance, player, playback, sound, downloads, devices, account, data, about
    var id: String { rawValue }

    var title: String {
        switch self {
        case .appearance: "Appearance"
        case .player: "Player"
        case .playback: "Playback"
        case .sound: "Sound"
        case .downloads: "Downloads"
        case .devices: "Phone and menu bar"
        case .account: "Account"
        case .data: "History and backup"
        case .about: "About"
        }
    }
    var icon: String {
        switch self {
        case .appearance: "paintpalette"
        case .player: "rectangle.inset.filled"
        case .playback: "play.circle"
        case .sound: "slider.vertical.3"
        case .downloads: "arrow.down.circle"
        case .devices: "smartphone"
        case .account: "person.crop.circle"
        case .data: "clock.arrow.circlepath"
        case .about: "info.circle"
        }
    }
}

struct SettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        HStack(spacing: 0) {
            VStack(spacing: 2) {
                ForEach(SettingsPage.allCases) { SettingsRow(page: $0) }
                Spacer()
            }
            .padding(.horizontal, 10).padding(.top, 4)
            .frame(width: 206)
            .background(Color.veil(0.035).ignoresSafeArea())
            Form {
                switch model.settingsPage {
                case .appearance: AppearancePage()
                case .player: PlayerPage()
                case .playback: PlaybackPage()
                case .sound: SoundPage()
                case .downloads: DownloadsPage()
                case .devices: DevicesPage()
                case .account: AccountPage()
                case .data: DataPage()
                case .about: AboutPage()
                }
            }
            .formStyle(.grouped)
            .scrollContentBackground(.hidden)
            .id(model.settingsPage)
        }
        .frame(width: 800, height: 600)
        .navigationTitle(model.settingsPage.title)
        .toolbarBackgroundVisibility(.hidden, for: .windowToolbar)
        .containerBackground(for: .window) {
            AmbientBackdrop(url: model.player.current?.track.thumbnail, palette: model.coverPalette)
        }
        .tint(model.palette.accent.color)
        .preferredColorScheme(PrefStore.shared.look.dark ? .dark : .light)
    }
}

private struct SettingsRow: View {
    let page: SettingsPage
    @Environment(AppModel.self) private var model
    @State private var hover = false

    var body: some View {
        let on = model.settingsPage == page
        Button { model.settingsPage = page } label: {
            HStack(spacing: 11) {
                Image(systemName: page.icon).font(.system(size: 14, weight: .medium)).frame(width: 20).foregroundStyle(on ? .ink1 : .ink2)
                Text(page.title).font(.system(size: 13.5, weight: on ? .semibold : .medium)).foregroundStyle(.ink1).lineLimit(1).fixedSize()
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 11).frame(height: 34)
            .background(RoundedRectangle(cornerRadius: corner(9), style: .continuous).fill(.veil(on ? 0.13 : hover ? 0.06 : 0)))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .onHover { hover = $0 }
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// A choice shown as a row of buttons.
private struct Choice<T: Hashable>: View {
    let title: String
    @Binding var value: T
    let options: [(T, String)]

    init(_ title: String, _ value: Binding<T>, _ options: [(T, String)]) { (self.title, _value, self.options) = (title, value, options) }

    var body: some View {
        Picker(title, selection: $value) { ForEach(options, id: \.0) { Text($0.1).tag($0.0) } }.pickerStyle(.segmented)
    }
}

private struct Note: View {
    let text: String
    init(_ t: String) { text = t }
    var body: some View { Text(text).font(.callout).foregroundStyle(.secondary) }
}

// MARK: - Appearance

private struct AppearancePage: View {
    @Bindable private var store = PrefStore.shared

    var body: some View {
        Section {
            Choice("Theme", $store.now.theme, [(.system, "Automatic"), (.light, "Light"), (.dark, "Dark")])
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 12), count: 4), spacing: 14) {
                ForEach(Skin.allCases) { SkinTile(skin: $0) }
            }
            .padding(.vertical, 6)
            if store.look.dark { Toggle("True black", isOn: $store.now.black) }
        }
        Section("Color") {
            Picker("Buttons and highlights", selection: $store.now.accent) {
                Text("From the cover").tag(AccentSource.cover)
                Text("From the theme").tag(AccentSource.theme)
                Text("Same as macOS").tag(AccentSource.system)
                Text("My own").tag(AccentSource.custom)
            }
            if store.now.accent == .custom {
                LabeledContent("Hue") {
                    Slider(value: $store.now.hue, in: 0...360)
                        .tint(Color(hue: store.now.hue / 360, saturation: 0.6, brightness: 0.95))
                        .frame(width: 260)
                }
            }
            Picker("Background", selection: $store.now.backdrop) {
                Text("Cover everywhere").tag(BackdropStyle.aurora)
                Text("Soft glow").tag(BackdropStyle.glow)
                Text("Player only").tag(BackdropStyle.clean)
                Text("None").tag(BackdropStyle.plain)
            }
        }
        Section("Shape") {
            Choice("Glass", $store.now.glass, [(.liquid, "Liquid"), (.frosted, "Frosted"), (.solid, "Solid")])
            Choice("Titles", $store.now.type, [(.loud, "Wide"), (.clean, "Plain"), (.system, "Rounded")])
            Choice("Corners", $store.now.corners, [(.sharp, "Sharp"), (.soft, "Soft"), (.round, "Round")])
            Choice("Song rows", $store.now.density, [(.comfortable, "Roomy"), (.compact, "Compact")])
            Toggle("Animations", isOn: $store.now.motion)
        }
        Section("Browsing") {
            Choice("Open the app on", $store.now.startTab, [(.home, "Home"), (.library, "Liked songs"), (.search, "Search")])
            Toggle("Show recently played on Home", isOn: $store.now.showRecent)
        }
    }
}

/// A theme as it looks: its ground, a card on it and its color.
private struct SkinTile: View {
    @Bindable private var store = PrefStore.shared
    let skin: Skin

    var body: some View {
        let l = Look.colors(skin, dark: store.look.dark), on = store.now.skin == skin
        Button {
            var p = store.now
            p.skin = skin
            // A theme's colors only show where the cover's don't cover them.
            if p.accent == .cover { p.accent = .theme }
            if p.backdrop == .aurora { p.backdrop = .glow }
            withAnimation(motion(.easeInOut(duration: 0.35))) { store.now = p }
        } label: {
            VStack(spacing: 6) {
                RoundedRectangle(cornerRadius: 12, style: .continuous).fill(l.ground.color)
                    .overlay(alignment: .bottomLeading) {
                        HStack(spacing: 6) {
                            RoundedRectangle(cornerRadius: 5).fill(l.raised.color).frame(width: 22, height: 22)
                            VStack(alignment: .leading, spacing: 4) {
                                Capsule().fill(l.ink1).frame(width: 34, height: 4)
                                Capsule().fill(l.ink3).frame(width: 22, height: 4)
                            }
                            Spacer(minLength: 0)
                            Circle().fill(l.accent.color).frame(width: 14, height: 14)
                        }
                        .padding(8)
                    }
                    .frame(height: 58)
                    .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(on ? AnyShapeStyle(.tint) : AnyShapeStyle(.primary.opacity(0.14)), lineWidth: on ? 2.5 : 1))
                Text(skin.name).font(.callout.weight(on ? .semibold : .regular))
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

// MARK: - Player

private struct PlayerPage: View {
    @Bindable private var store = PrefStore.shared
    var body: some View {
        Section {
            Choice("Cover", $store.now.cover, [(.deck, "Card"), (.full, "Full height"), (.vinyl, "Record")])
            Choice("Progress", $store.now.scrub, [(.line, "Line"), (.wave, "Wave"), (.bars, "Bars")])
            Picker("Skip forward and back by", selection: $store.now.seekStep) { ForEach([5, 10, 15, 30], id: \.self) { Text("\($0) seconds").tag($0) } }
            Toggle("Volume in the player", isOn: $store.now.volumeBar)
            Toggle("Keep the display on while the player is open", isOn: $store.now.keepScreenOn)
        }
        Section("Lyrics") {
            Choice("Size", $store.now.lyricSize, [(.small, "Small"), (.medium, "Medium"), (.large, "Large")])
            Toggle("Show other scripts in Latin letters", isOn: $store.now.lyricsInLatin)
        }
    }
}

// MARK: - Playback

private struct PlaybackPage: View {
    @Environment(AppModel.self) private var model
    @Bindable private var store = PrefStore.shared
    @State private var covers: Int64 = 0
    @State private var songs: Int64 = 0

    var body: some View {
        Section {
            Toggle(isOn: $store.now.autoplay) {
                Text("Keep playing")
                Text("When your queue ends, songs like the last one follow.")
            }
            Toggle("Pause when headphones disconnect", isOn: $store.now.pauseOnUnplug)
        }
        Section {
            Picker("Streaming quality", selection: $store.now.quality) {
                Text("High").tag(Quality.high)
                Text("Data saver").tag(Quality.saver)
            }
        } footer: { Note("Takes effect with the next song.") }
        Section {
            LabeledContent("Songs you've streamed", value: songs.formatted(.byteCount(style: .file)))
            Picker("Keep up to", selection: $store.now.cacheMb) {
                ForEach([256, 512, 1024, 2048, 4096], id: \.self) { Text($0 < 1024 ? "\($0) MB" : "\($0 / 1024) GB").tag($0) }
            }
            .onChange(of: store.now.cacheMb) { _, mb in Task { songs = await Task.detached { StreamCache.trim(toMB: mb); return Places.size(of: StreamCache.dir) }.value } }
            Button("Clear Streamed Songs") { Task { songs = await Task.detached { StreamCache.clear(); return Places.size(of: StreamCache.dir) }.value } }.disabled(songs == 0)
        } header: { Text("Storage") } footer: { Note("These start at once the next time, even offline. The ones you haven't played for longest make room for new ones.") }
        Section {
            LabeledContent("Covers", value: covers.formatted(.byteCount(style: .file)))
            Button("Clear Covers") {
                Task {
                    await Artwork.shared.clear()
                    covers = Artwork.size
                }
            }
        }
        .task { (covers, songs) = await Task.detached { (Artwork.size, Places.size(of: StreamCache.dir)) }.value }
    }
}

// MARK: - Sound

private struct SoundPage: View {
    @Bindable private var store = PrefStore.shared
    var body: some View {
        Section {
            Toggle("Equalizer", isOn: $store.now.eqOn)
            LabeledContent("Preset") { PresetMenu() }
            EqCurve().frame(height: 180).padding(.vertical, 6).opacity(store.now.eqOn ? 1 : 0.45)
            Amount("Bass", value: $store.now.bass, in: 0...1, text: "\(Int(store.now.bass * 100))%", rest: 0).disabled(!store.now.eqOn)
            Amount("Louder", value: $store.now.boost, in: 0...10, text: String(format: "+%.0f dB", store.now.boost), rest: 0).disabled(!store.now.eqOn)
        }
        Section("Speed and pitch") {
            Amount("Speed", value: $store.now.speed, in: 0.5...2, text: times(store.now.speed), rest: 1)
            Amount("Pitch", value: $store.now.pitch, in: 0.5...2, text: times(store.now.pitch), rest: 1)
            Toggle("Hurry through silence", isOn: $store.now.skipSilence)
        }
        Section {
            LabeledContent("Fade between songs") {
                HStack {
                    Slider(value: Binding(get: { Double(store.now.fadeSecs) }, set: { store.now.fadeSecs = Int($0.rounded()) }), in: 0...12, step: 1).frame(width: 220)
                    Text(store.now.fadeSecs == 0 ? "Off" : "\(store.now.fadeSecs) s").monospacedDigit().foregroundStyle(.secondary).frame(width: 34, alignment: .trailing)
                }
            }
        }
        Section {
            Button("Reset Sound") {
                var p = store.now
                let d = Prefs()
                (p.eqOn, p.eq, p.bass, p.boost, p.speed, p.pitch, p.skipSilence, p.fadeSecs) = (d.eqOn, d.eq, d.bass, d.boost, d.speed, d.pitch, d.skipSilence, d.fadeSecs)
                withAnimation(motion(.spring(response: 0.4, dampingFraction: 0.75))) { store.now = p }
            }
        } footer: { Note("With everything here at rest, songs play untouched.") }
    }
}

// MARK: - Downloads

private struct DownloadsPage: View {
    @Environment(AppModel.self) private var model
    @Bindable private var store = PrefStore.shared
    @State private var clearing = false

    var body: some View {
        let d = model.downloads
        Section {
            Picker("Quality", selection: $store.now.downloadQuality) {
                Text("High").tag(Quality.high)
                Text("Smaller files").tag(Quality.saver)
            }
            Toggle("Wait on a phone's hotspot", isOn: $store.now.downloadOnWifi)
            Toggle("Download every song I like", isOn: $store.now.downloadLiked)
                .onChange(of: store.now.downloadLiked) { _, on in if on { model.downloadLiked() } }
        }
        Section("On this Mac") {
            LabeledContent("Downloaded", value: "\(songs(d.saved.count)), \(d.bytes.formatted(.byteCount(style: .file)))")
            Button("Remove All Downloads…", role: .destructive) { clearing = true }.disabled(d.saved.isEmpty)
        }
        .confirmationDialog("Remove all \(songs(d.saved.count)) from this Mac?", isPresented: $clearing) {
            Button("Remove Downloads", role: .destructive) { d.remove(Array(d.saved.keys)) }
        } message: { Text("Copies in your Music folder stay. You can download the songs again.") }
        Section {
            Button("Show Music Folder") {
                try? FileManager.default.createDirectory(at: Places.music, withIntermediateDirectories: true)
                NSWorkspace.shared.open(Places.music)
            }
        } header: { Text("For other apps") } footer: {
            Note("“Save File to Music Folder” on a song, album or playlist puts ordinary files with covers in Music › Humset Music, for any other app.")
        }
    }
}

// MARK: - Phone and menu bar

private struct DevicesPage: View {
    @AppStorage(MenuBarPrefs.shown) private var menuBar = true
    @AppStorage(MenuBarPrefs.title) private var menuTitle = true
    var body: some View {
        PhoneSection()
        Section("Menu bar") {
            Toggle("Show Humset Music in the menu bar", isOn: $menuBar)
            Toggle("Show the song's name beside it", isOn: $menuTitle).disabled(!menuBar)
        }
    }
}

// MARK: - Account

private struct AccountPage: View {
    @Environment(AppModel.self) private var model
    @State private var leaving = false

    var body: some View {
        if model.signedIn {
            Section {
                HStack(spacing: 14) {
                    ArtworkView(url: model.account.photo, size: 56, circle: true)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(model.account.name ?? "Signed in").font(.title3.weight(.semibold))
                        Text(model.account.handle ?? "YouTube Music").foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Sign Out…") { leaving = true }
                }
                if model.account.expired {
                    HStack {
                        Text("YouTube no longer accepts this sign-in.").foregroundStyle(.warn)
                        Spacer()
                        Button("Sign In Again…") { model.showSignIn = true }
                    }
                }
                if !model.likes.unsent.isEmpty { Note("\(songs(model.likes.unsent.count)) you liked will be sent to YouTube.") }
            } footer: { Note("Used only for your library and likes. Playback never uses your account.") }
            .confirmationDialog("Sign out of YouTube Music?", isPresented: $leaving) {
                Button("Sign Out", role: .destructive) { model.signOut() }
            } message: { Text("Your playlists on this Mac and your downloads stay.") }
            .task { if model.account.name == nil { model.account.refresh() } }
        } else {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Bring in your YouTube library").font(.title3.weight(.semibold))
                    Text("Your liked songs, playlists and albums show up here, and the songs you like go to YouTube.").foregroundStyle(.secondary)
                    Button("Sign In…") { model.showSignIn = true }.controlSize(.large)
                }
                .padding(.vertical, 4)
                if !model.likes.unsent.isEmpty { Note("\(songs(model.likes.unsent.count)) you liked will be sent once you sign in.") }
            } footer: { Note("You sign in on Google's own page. The sign-in is kept in your Mac's Keychain.") }
        }
    }
}

// MARK: - History and backup

/// The same file the Android app writes, so playlists and settings can move between the two.
nonisolated struct Backup {
    var made: Date
    var settings: [String: Any]
    var playlists: [Playlists.Stored]

    init?(_ data: Data) {
        guard let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              o["app"] as? String == "Humset Music",
              let s = o["settings"] as? [String: Any], let p = o["playlists"],
              let raw = try? JSONSerialization.data(withJSONObject: p),
              let list = try? JSONDecoder().decode([Playlists.Stored].self, from: raw)
        else { return nil }
        made = Date(timeIntervalSince1970: ((o["made"] as? NSNumber)?.doubleValue ?? 0) / 1000)
        settings = s
        playlists = list
    }

    static func write(_ p: Prefs, _ list: [Playlists.Stored]) throws -> Data {
        let lists = try JSONSerialization.jsonObject(with: JSONEncoder().encode(list))
        return try JSONSerialization.data(withJSONObject: [
            "app": "Humset Music", "format": 1, "made": Int64(Date().timeIntervalSince1970 * 1000), "settings": p.json, "playlists": lists,
        ] as [String: Any], options: [.prettyPrinted, .sortedKeys])
    }
}

private struct DataPage: View {
    @Environment(AppModel.self) private var model
    @Bindable private var store = PrefStore.shared
    @State private var found: Backup?
    @State private var line: String?

    var body: some View {
        Section {
            Toggle(isOn: $store.now.keepHistory) {
                Text("Keep listening history")
                Text("Songs you play show up in Recently played.")
            }
            Button("Clear Search History") { model.clearRecentSearches(); line = "Search history cleared." }.disabled(model.recentSearches.isEmpty)
        }
        Section {
            HStack {
                Button("Back Up…", action: save)
                Button("Restore…", action: open)
                Spacer()
                if let line { Text(line).foregroundStyle(.secondary) }
            }
        } header: { Text("Backup") } footer: {
            Note("Your settings and the playlists on this Mac, in one file. Humset Music on your phone opens it too.")
        }
        .confirmationDialog("Restore this backup?", isPresented: Binding(get: { found != nil }, set: { if !$0 { found = nil } }), presenting: found) { b in
            Button("Restore") {
                PrefStore.shared.now = Prefs(b.settings)
                model.playlists.replace(b.playlists)
                line = "Backup restored."
            }
        } message: { b in
            Text("From \(b.made.formatted(date: .long, time: .omitted)): settings and \(b.playlists.count) playlist\(b.playlists.count == 1 ? "" : "s"). They replace what is here now.")
        }
    }

    private func save() {
        let p = NSSavePanel()
        p.allowedContentTypes = [.json]
        p.nameFieldStringValue = "Humset Music backup \(Date().formatted(.iso8601.year().month().day())).json"
        guard p.runModal() == .OK, let u = p.url else { return }
        do {
            try Backup.write(prefs, model.playlists.stored).write(to: u, options: .atomic)
            line = "Backup saved."
        } catch { line = "It couldn't be saved there." }
    }

    private func open() {
        let p = NSOpenPanel()
        p.allowedContentTypes = [.json]
        guard p.runModal() == .OK, let u = p.url else { return }
        found = (try? Data(contentsOf: u)).flatMap { Backup($0) }
        line = found == nil ? "That file isn't a Humset Music backup." : nil
    }
}

// MARK: - About

private struct AboutPage: View {
    @Environment(AppModel.self) private var model
    @State private var busy = false

    var body: some View {
        Section {
            HStack(spacing: 14) {
                Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 60, height: 60)
                VStack(alignment: .leading, spacing: 3) {
                    Text("Humset Music").font(.title3.weight(.semibold))
                    Text("Version \(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "")").foregroundStyle(.secondary)
                }
                Spacer()
                Button("Check for Updates…") { Updater.shared.check() }.disabled(!Updater.shared.canCheck)
            }
            Toggle("Look for new versions every day", isOn: Binding(get: { Updater.shared.daily }, set: { Updater.shared.daily = $0 }))
        }
        Section {
            LabeledContent("yt-dlp", value: model.helper?.ytdlpVersion ?? "not installed")
            LabeledContent("Deno", value: model.helper?.denoPresent == true ? "installed" : "missing")
            LabeledContent("Python", value: model.helper?.python ?? "not found")
            if let ms = model.player.lastStartMs { LabeledContent("Last click to sound", value: "\(ms) ms") }
            HStack {
                Button("Update yt-dlp") { run { await model.checkHelpers(force: true) } }
                Button("Use Previous yt-dlp") { run { await model.rollbackHelpers() } }
                if busy { ProgressView().controlSize(.small) }
            }
        } header: { Text("Playback helpers") } footer: {
            Note(model.helper?.message.isEmpty == false ? model.helper!.message : "YouTube changes now and then. If songs stop playing, update yt-dlp here.")
        }
        .task { model.helper = await model.client.helperStatus() }
    }

    private func run(_ f: @escaping () async -> Void) {
        busy = true
        Task { await f(); busy = false }
    }
}
