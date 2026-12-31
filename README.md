<div align="center">

<img src="docs/images/icon.png" width="112" alt="Humset Music icon">

# Humset Music

**A fast, native player for YouTube Music on Mac and Android.**

Real SwiftUI on the Mac. Real Jetpack Compose on Android. One Rust core behind both.

[![Latest release](https://img.shields.io/github/v/release/GetMacapy/humset-music?color=FF5B3A&label=release)](https://github.com/GetMacapy/humset-music/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-121214)](LICENSE)
![macOS 26+](https://img.shields.io/badge/macOS-26%2B-555?logo=apple&logoColor=white)
![Android 10+](https://img.shields.io/badge/Android-10%2B-555?logo=android&logoColor=white)

[**Download for Mac**](https://github.com/GetMacapy/humset-music/releases/download/mac-v0.8.0/Humset-Music-0.8.0.dmg) · [**Download for Android**](https://github.com/GetMacapy/humset-music/releases/latest) · [Features](#features) · [How it works](#how-it-works) · [FAQ](#faq)

<img src="docs/images/hero.webp" alt="Humset Music on a Mac, with the Android app in front of it">

</div>

## Why Humset Music

Most players for YouTube Music are the website in a window. Humset Music is two native apps: they start quickly,
follow the platform they run on, and keep playing when the network doesn't. Your phone and your Mac know about each
other, so you can start a song on one and carry on with it on the other.

## Features

**Listening**
- The next song is loaded ahead of time, so it follows without a wait
- Synced lyrics, with a choice of versions and an option to show them in Latin letters
- Radio from any song, and autoplay when the queue runs out
- Songs you have heard are kept, so they start at once the next time
- Playback that recovers by itself after a dropped connection

**Sound**
- Five-band equalizer with presets, extra bass and loudness
- Speed and pitch, fades between songs, and a way to hurry through silence
- Sleep timer, by minutes or at the end of the song

**Your music**
- Search, albums, artists, playlists, moods and genres
- Works without an account. Sign in to see your library and send your likes to YouTube
- Playlists of your own, kept on your device
- Downloads for listening offline, and copies in your Music folder for other apps

**Phone and Mac together**
- See and control what the other device is playing
- Move the music across, at the same spot in the song
- Direct over your home Wi-Fi and encrypted, with nothing in between

**Your look**
- Eight themes, each in light and dark, with true black for OLED screens
- Colors taken from the album cover, or an accent you choose
- Liquid, frosted or solid glass, plus cover, corner and title styles

## Screenshots

### Android

<img src="docs/images/android.webp" alt="Android: home, now playing, synced lyrics and equalizer">

### Mac

| Now playing, with synced lyrics | A light theme |
| :---: | :---: |
| <img src="docs/images/mac-lyrics.webp" alt="Mac: now playing with synced lyrics"> | <img src="docs/images/mac-light.webp" alt="Mac: an album in the light Starlight theme"> |

<sub>The songs, artists, lyrics and covers in these pictures are invented for the screenshots.</sub>

## Install

### Android

Needs Android 10 or later. Runs on 64-bit and 32-bit ARM phones, and on x86_64 devices.

1. Download an APK from the [latest release](https://github.com/GetMacapy/humset-music/releases/latest). `arm64-v8a` is
   for nearly all phones, `armeabi-v7a` for old 32-bit ones, and `all` works everywhere but is more than twice the size.
2. Open it, and allow your browser or file manager to install apps if Android asks.
3. That's it. New versions show up in the app, under **Settings › Updates**.

### Mac

Needs an Apple silicon Mac with macOS 26 or later. Everything it uses is inside, or downloaded the first time it opens.

1. Download [the installer](https://github.com/GetMacapy/humset-music/releases/download/mac-v0.8.0/Humset-Music-0.8.0.dmg), open it and drag Humset Music to Applications.
2. Open the app. The first time, macOS says it can't check it, because it isn't signed with a paid Apple developer
   account. Close that message, go to **System Settings › Privacy & Security**, and choose **Open Anyway**.
3. That's it. The app looks for new versions every day and offers to install them. You can also choose
   **Humset Music › Check for Updates…**

To build either app yourself, see the [developer guide](docs/DEVELOPMENT.md).

### Connect your phone and Mac

With both on the same Wi-Fi, choose **Settings › Phone and menu bar** on the Mac to pair a phone. On the phone, open
**Settings › Your Mac**, tap your Mac and enter the code it shows.

<details>
<summary><b>Mac keyboard shortcuts</b></summary>

| Shortcut | Does |
| --- | --- |
| <kbd>Space</kbd> | Play or pause |
| <kbd>⌘</kbd> <kbd>→</kbd> / <kbd>⌘</kbd> <kbd>←</kbd> | Next or previous song |
| <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>→</kbd> / <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>←</kbd> | Forward or back in the song |
| <kbd>⌘</kbd> <kbd>↑</kbd> / <kbd>⌘</kbd> <kbd>↓</kbd> | Volume |
| <kbd>⌘</kbd> <kbd>L</kbd> | Like the song |
| <kbd>⌘</kbd> <kbd>F</kbd> | Search |
| <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>L</kbd> | Now playing and lyrics |
| <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>U</kbd> | Queue |
| <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>E</kbd> | Equalizer on or off |
| <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>S</kbd> / <kbd>⌥</kbd> <kbd>⌘</kbd> <kbd>R</kbd> | Shuffle, repeat |
| <kbd>⇧</kbd> <kbd>⌘</kbd> <kbd>O</kbd> | Open a copied YouTube link |

</details>

## How it works

```mermaid
flowchart LR
    mac["Mac app<br/>SwiftUI"] --> core
    android["Android app<br/>Jetpack Compose"] --> core
    core["Rust core<br/>search, library, queue, cache, sync"] --> ytm["YouTube Music"]
    core --> helper["yt-dlp<br/>finds the audio"]
    core --> lyrics["LRCLIB<br/>synced lyrics"]
    mac <-. "encrypted, on your Wi-Fi" .-> android
```

The Rust core does everything that isn't on screen, so both apps behave the same way. Each app is written for its own
platform on top of it, through bindings made by [UniFFI](https://github.com/mozilla/uniffi-rs). The audio is found by
[yt-dlp](https://github.com/yt-dlp/yt-dlp), which the app downloads on first launch, checks against its published
checksum and keeps up to date.

## Privacy

- No analytics, no ads and no Humset server. The apps talk to YouTube, Google (when you sign in), LRCLIB for lyrics and
  GitHub for updates.
- Your sign-in is kept in the Mac's Keychain, or encrypted with a key from Android's Keystore. Looking up a song's audio
  never uses your account.
- History, playlists, downloads and settings stay on your devices.

## FAQ

<details>
<summary><b>Why does it say YouTube wants to check I'm a person?</b></summary>

YouTube sometimes refuses requests from a network for a while. Humset Music doesn't try to get around that. It waits,
plays songs you already have, and tries again by itself. Switching between Wi-Fi and mobile data often helps, and
downloaded songs always play.
</details>

<details>
<summary><b>Do I need YouTube Premium, or an account?</b></summary>

Neither is needed to search and listen. Signing in adds your library and your likes.
</details>

<details>
<summary><b>Is this an official YouTube app?</b></summary>

No. See the [disclaimer](#disclaimer).
</details>

<details>
<summary><b>Is there a version for iPhone, Windows or Linux?</b></summary>

No, only Mac and Android.
</details>

## Contributing

Bug reports and pull requests are welcome. For a bug, please [open an issue](https://github.com/GetMacapy/humset-music/issues)
with your device, the app's version and what you did. The [developer guide](docs/DEVELOPMENT.md) covers building, testing
and how the code is laid out.

## Disclaimer

Humset Music is an independent project. It is **not affiliated with, endorsed by or connected to YouTube or Google**.
YouTube and YouTube Music are trademarks of Google LLC. The app plays audio outside YouTube's own player, which may go
against YouTube's terms of service, and you are responsible for how you use it. Please support the artists you listen to.

## License

[MIT](LICENSE), for this project's own code. Libraries, the tools the app downloads (yt-dlp and, on the Mac, Deno),
and Sparkle and Python inside the Mac app keep their own licenses. The Mona Sans font in the Android app is under the
[SIL Open Font License](android/app/src/main/assets/licenses/MonaSans-OFL.txt). `core/fixtures/` holds YouTube responses
saved for tests; what they describe belongs to its owners.

Built with the help of [yt-dlp](https://github.com/yt-dlp/yt-dlp), [LRCLIB](https://lrclib.net),
[UniFFI](https://github.com/mozilla/uniffi-rs), [Sparkle](https://sparkle-project.org), [Chaquopy](https://chaquo.com/chaquopy/) and
[Media3](https://github.com/androidx/media).
