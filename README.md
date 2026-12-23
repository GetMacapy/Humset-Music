# Humset Music

A native music player for YouTube Music on Mac (SwiftUI) and Android (Jetpack Compose), with a
shared Rust core and yt-dlp for streams.

**Not affiliated with, endorsed by or connected to YouTube or Google.** YouTube and YouTube Music are
trademarks of Google LLC. The app plays audio outside YouTube's own player, which may go against
YouTube's terms of service. You are responsible for how you use it; please support the artists you
listen to. YouTube sometimes refuses requests ("confirm you're not a bot"): the app waits, plays saved
songs meanwhile and tries again. It does not try to get around that check.

## Build and run

Needs Xcode, Rust, XcodeGen and Python 3.10+ (Homebrew's is used first).

    scripts/build-core.sh
    xcodegen generate --spec mac/project.yml
    xcodebuild -project mac/HumsetMusic.xcodeproj -scheme HumsetMusic -derivedDataPath build/dd build
    open "build/dd/Build/Products/Debug/Humset Music.app"

The first command generates the Swift bindings before XcodeGen lists the project sources.
Xcode rebuilds the Rust core and bindings when building the app. On first launch the app installs yt-dlp and Deno into
`~/Library/Application Support/Humset Music/helpers`, checking each published checksum.

For an optimised build add `-configuration Release`; it ends up in `build/dd/Build/Products/Release`.
A finished copy is in `dist/Humset Music.app`.

The Mac app has what the Android app has: likes that go to YouTube, playlists of its own, downloads,
equalizer, speed and pitch, sleep timer, themes and a settings window. Backups open in both. The pieces:
`Models/Prefs.swift` (settings), `Images/Look.swift` (themes and glass), `Player/Sound.swift` (equalizer),
`Player/SongFeed.swift` (streaming and the cache of streamed songs), `Models/Downloads.swift`.

To try a build without touching your library, phone or Keychain, run it with `HUMSET_TEST_DATA` set to
an empty folder. Built with `SWIFT_ACTIVE_COMPILATION_CONDITIONS=HUMSET_TEST` it also follows a
`steps.txt` put in that folder and saves pictures of its windows there (`mac/app/Testing/TestDriver.swift`).

The Android app: `scripts/build-android.sh`, which writes `dist/Humset-Music.apk`. Its look lives in
`ui/Theme.kt` (colors, type), `ui/Glass.kt` (the glass itself) and `ui/Dock.kt` (the tabs and mini player).

The Android app finds new versions in the releases of `GetMacapy/humset-music` (set `HUMSET_RELEASES_REPO` to a GitHub `owner/repo` to use another). To publish one: raise `versionCode` and `versionName` in `android/app/build.gradle.kts`, commit, push, then run `scripts/release-android.sh "What changed"`.
The same variable sets the destination for `scripts/release-android.sh`. Releases are signed with the
debug key of the Mac that builds them, and the app only installs an update signed with the same key as itself.

The app ID is `local.humset.app` on Mac and Android. Install it separately, import a Humset Music
backup if needed, and pair the two new installs using the code shown on the Mac.

## The bridge: phone and Mac together

Once the phone is paired (Settings on the Mac, "Your Mac" on the phone), the two keep a
connection open on the same Wi-Fi. Each shows what the other plays, can control it, and can
take the music over where it is. On the Mac it lives in the menu bar and the player bar, on the
phone in a strip above the mini player and in the full player.

- `core/src/link.rs`: the connection. It runs on the sync port, keys come from the pairing
  token (which is never sent on it) and every message is sealed.
- Moving music never leaves a gap in silence: the old device stops only once the new one plays.
- `mac/app/Models/Bridge.swift` and `mac/app/Views/MenuBar.swift` on the Mac, `Link.kt` and
  `ui/Devices.kt` on Android. `ReadyService` keeps the phone reachable while its app is closed.

## Layout

    core/           Rust, shared by both apps: api, parse, store, queue, stream, lyrics, updater, sync, link
    mac/            The Mac app; project.yml makes its Xcode project
    mac/app/        SwiftUI app: Views, Models, Player, Images
    mac/app/AppIcon.icon  App icon (opens in Icon Composer)
    mac/bridge/     CoreClient, the one actor around the generated bindings (Generated/)
    android/        Jetpack Compose app on the same Rust core
    core/fixtures/  Saved YouTube responses (signed out)
    tools/probe     search · page · radio · lyrics · stream · measure · live · helpers

## Tests

    cd core && cargo test          # parsers on fixtures, queue invariants, store
    tools/probe live               # the daily live check
    tools/probe measure 50         # milestone 0 lookup timing

## License

MIT, see [LICENSE](LICENSE). It covers this project's own code. Libraries, and the tools the app downloads
when it first runs (yt-dlp and, on the Mac, Deno), keep their own licenses. The Mona Sans font in the Android app is under the SIL
Open Font License (`android/app/src/main/assets/licenses/MonaSans-OFL.txt`). `core/fixtures/` holds
YouTube responses saved for tests; the content they describe belongs to its owners.
