<p align="center"><img src="design/icons/BiliMusic.png" width="92" alt="BiliMusic"></p>

# BiliMusic

[Android 2.0.0 Preview 1](https://github.com/wzp100/BiliMusic/releases/tag/v2.0.0-preview.1) · [Stable 1.1.0](https://github.com/wzp100/BiliMusic/releases/tag/v1.1.0)

Download `BiliMusic-Android-2.0.0-preview.1.apk` from the preview release and verify it against `SHA256SUMS.txt`. This Android preview runs on 64-bit Android 8.0 and later. Its application ID is `com.hanversion.bilimusic.preview`, so version 1.1.0 can remain installed. Keep the old app and export its playlists first. If you use WebDAV, back up `bilimusic/sync.json` and disable auto-sync on the old client before importing. See the [migration guide](docs/migration.md#android-110). Other native packages still require platform verification.

Turn videos, multi-part uploads and Bilibili collections into a music library. Search videos and creators, manage the play queue, follow timed subtitles, choose alternate lyrics, download eligible audio and sync playlists and favorites over WebDAV.

[简体中文](README.md) · [Migration](docs/migration.md) · [Build and test](docs/build.md) · [Architecture](docs/architecture.md)

<p align="center">
  <img src="tests/screenshots/android/phone-player.png" height="324" alt="Android player">
  <img src="tests/screenshots/android/tablet-lyrics-dark.png" height="324" alt="Android tablet lyrics">
</p>

These images are from the Compose host regression suite with synthetic data.

## Upgrading

Export your playlists, back up the old application data and keep a copy of `bilimusic/sync.json` before upgrading. Quit the old app completely. The new core can read the v1 playlist and sync formats and import legacy desktop and Apple settings. It leaves the original files in place. Sign in again and re-enter WebDAV credentials after moving from Electron. The one-way upload and download actions replace the destination data.

## Development

Native clients link to one Rust library for networking, account workflows, playback policy, lyrics, downloads, synchronization and SQLite. Audio and OS integration stay native. The user verification challenge is the only embedded web surface.

| Target | Client and engine | Build |
|---|---|---|
| Android 8+, ARM64 and x86_64 | Kotlin, Jetpack Compose, Media3 | `cargo xtask build android` |
| iOS and iPadOS 17+ | SwiftUI, AVFoundation | `cargo xtask build ios` |
| macOS 14+ | SwiftUI, AVFoundation | `cargo xtask build macos` |
| Windows 10 version 2004+, x64 | C#, WinUI 3, MediaPlayer | `cargo xtask build windows` |

Install rustup, Git and a native compiler. Start at the repository root.

```bash
cargo xtask doctor
cargo xtask status --json
cargo xtask check
```

The toolchain file pins the Rust version. Build, test and package commands regenerate language bindings and platform design resources. Android requires JDK 21, Gradle 8.13, SDK 35 and NDK 27.2.12479018. Apple builds require macOS, Xcode 16 or later and XcodeGen. Windows builds require .NET 8, the MSVC C++ toolchain and Windows SDK 26100.

Run `cargo xtask test bindings` for native calls in Kotlin, Swift and C#. Use `cargo xtask test android`, `cargo xtask test apple` and `cargo xtask test windows` on the corresponding hosts. CI merges the reports and runs `cargo xtask parity`. Each applicable feature needs a passing result for the current revision and source fingerprint. Missing evidence blocks verification. Inspect `build/reports/parity.md` for details.

See [AGENTS.md](AGENTS.md) for repository conventions. The original application was designed and developed by MikannQAQ and credited to Hanversion.

For personal use, research and learning. This project is independent of Bilibili, Apple and the service providers. Respect applicable law, copyrights and service terms. Access and save only content you are entitled to use.
