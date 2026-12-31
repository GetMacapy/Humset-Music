# Developer guide

## Layout

    core/           Rust, shared by both apps: api, parse, store, queue, stream, lyrics, updater, sync, link
    core/fixtures/  YouTube responses saved for tests (signed out)
    mac/            The Mac app; project.yml makes its Xcode project
    mac/app/        SwiftUI: Views, Models, Player, Images, AppIcon.icon (opens in Icon Composer)
    mac/bridge/     CoreClient, the one actor around the generated bindings (Generated/)
    android/        The Jetpack Compose app
    scripts/        Builds for both apps, and the Android release
    tools/probe     Runs one request against the real service and prints the result

Good places to start:

| What | Mac (`mac/app/`) | Android (`android/app/src/main/java/local/humset/`) |
| --- | --- | --- |
| Settings | `Models/Prefs.swift` | `Prefs.kt` |
| Themes and glass | `Images/Look.swift` | `ui/Theme.kt`, `ui/Glass.kt`, `ui/Jelly.kt` |
| Playback | `Player/PlayerController.swift`, `Player/SongFeed.swift` | `Player.kt`, `Audio.kt` |
| Equalizer | `Player/Sound.swift` | `Audio.kt` |
| Downloads | `Models/Downloads.swift` | `Downloads.kt` |
| The other device | `Models/Bridge.swift`, `Views/MenuBar.swift` | `Link.kt`, `ui/Devices.kt` |

## Mac

Needs [Xcode](https://developer.apple.com/xcode/), [Rust](https://rustup.rs) and XcodeGen (`brew install xcodegen`).

    scripts/fetch-mac.sh
    scripts/build-core.sh
    xcodegen generate --spec mac/project.yml
    xcodebuild -project mac/HumsetMusic.xcodeproj -scheme HumsetMusic -derivedDataPath build/dd build
    open "build/dd/Build/Products/Debug/Humset Music.app"

The first command downloads Sparkle and a small Python, both fixed versions, which go inside the app. The second makes
the Swift bindings, which XcodeGen needs to find. After that Xcode rebuilds the core by itself. On first launch the app
puts yt-dlp and Deno in `~/Library/Application Support/Humset Music/helpers`, checking each published checksum.

`scripts/build-mac.sh` does all of this and makes the installer, `dist/Humset-Music-<version>.dmg`. It also needs
Python 3.10 or later on the Mac.

To try a build without touching your library, phone or Keychain, run it with `HUMSET_TEST_DATA` set to an empty folder.
Built with `SWIFT_ACTIVE_COMPILATION_CONDITIONS=HUMSET_TEST` it also follows a `steps.txt` put in that folder and saves
pictures of its windows there (`mac/app/Testing/TestDriver.swift`).

### Releases

The app updates itself with [Sparkle](https://sparkle-project.org). It reads `mac/appcast.xml` from the main branch, and
installs a download only if it is signed with the project's update key. To publish a version:

1. Raise `CFBundleShortVersionString` and `CFBundleVersion` in `mac/project.yml`.
2. Commit and push.
3. Run `scripts/release-mac.sh "What changed"`.

It publishes the installer as `mac-v<version>`, then commits the new appcast and the README's download link. These
releases aren't marked as the latest one, because that is where the Android app looks for its own updates.

The private half of the key is in the maintainer's keychain, never in the repository. To release a fork, make a key with
`build/sparkle/bin/generate_keys` and change `SUPublicEDKey` and `SUFeedURL`.

## Android

Needs JDK 21, the Android SDK with an NDK, and Rust with the Android targets:

    rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
    scripts/build-android.sh

This writes `dist/Humset-Music.apk`. The scripts are written for a Mac, and use the SDK in `ANDROID_HOME`, or
`~/Library/Android/sdk`. The app is signed with your own debug key, so it can't be installed over a downloaded release,
and won't update to one.

### Glass

`ui/Glass.kt` holds the material, one shader for every floating part. `ui/Jelly.kt` holds how it moves: `Jelly` is what
a finger does to a piece of glass, `Sway` how a moving part stretches and settles. The dock's three pieces are drawn as
one body of glass in `ui/Dock.kt`, so they can run together. Glass follows two settings, Glass and Motion; with motion
off it holds still.

The launcher icon is drawn by `scripts/render-android-icon.py`, which needs numpy, pillow and scipy.

### Releases

The app finds new versions in the releases of `GetMacapy/humset-music`. Set `HUMSET_RELEASES_REPO` to a GitHub
`owner/repo` when building to use another. To publish one:

1. Raise `versionCode` and `versionName` in `android/app/build.gradle.kts`.
2. Commit and push.
3. Run `scripts/release-android.sh "What changed"`.

A release has three APKs: one for each kind of phone, and `-all` for every device. The updater takes the one made for the
phone. Versions up to 0.7.0 take whichever GitHub lists first, so `-all` has to stay first by name.

An update is installed only if it is newer and signed with the same key as the installed app.

## Phone and Mac together

Once paired, the two keep a connection open on the same Wi-Fi. Each shows what the other plays, can control it, and can
take the music over where it is.

- `core/src/link.rs` is the connection. It runs on the sync port. Its keys come from the pairing token, which is never
  sent on it, and every message is sealed.
- Moving music leaves no silence: the old device stops only once the new one plays.
- On Android, `ReadyService` keeps the phone reachable while the app is closed.

## When YouTube refuses

YouTube sometimes answers a lookup by asking for proof of a person. The app doesn't try to get around that:

- the core asks nothing for 90 seconds, then longer each time, up to 15 minutes. Another network may be asked at once;
- the player goes on to the next song it already has, and tries again by itself;
- the next song in the queue keeps being tried while the current one plays.

Please keep to this in changes: more requests only make a refusal last longer.

## Tests

    (cd core && cargo test)                    # parsers on fixtures, queue, store, link, pacing
    python3 core/tests/test_ytdlp_worker.py    # the yt-dlp worker
    tools/probe live                           # a few requests to the real service
    tools/probe measure 50                     # how long lookups take
