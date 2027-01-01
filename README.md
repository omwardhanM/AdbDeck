# <img src="assets/icon.png" width="40" height="40" align="left" alt="AdbDeck logo" /> AdbDeck

<br clear="left" />

[![GitHub Release](https://img.shields.io/github/v/release/omwardhanM/AdbDeck?label=Release&style=flat&labelColor=1e232e&color=0969da&logo=github&logoColor=white)](https://github.com/omwardhanM/AdbDeck/releases)
[![Android](https://img.shields.io/badge/-Android-3DDC84?style=flat&labelColor=1e232e&logo=android&logoColor=white)](#installation)
[![Material 3 Expressive](https://img.shields.io/badge/UI-Material%203%20Expressive-0061A4?style=flat&labelColor=1e232e&logo=jetpackcompose&logoColor=white)](#ui-screenshots)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3-7F52FF?style=flat&labelColor=1e232e&logo=kotlin&logoColor=white)](#architecture)
[![License](https://img.shields.io/github/license/omwardhanM/AdbDeck?label=License&style=flat&labelColor=1e232e&color=4b5563)](LICENSE)

A fast, lightweight, performance-oriented **multi-device Android TV & Set-Top Box remote control app** built natively with Kotlin, Jetpack Compose, and **Material 3 Expressive** — designed to work over local Wi-Fi including **Android-based STBs and boxes** without accounts, cloud relays, or heavy background bloat.

AdbDeck supports **all three** Android TV / STB pairing and control protocols behind a single UI-agnostic backend (`AdbDeckEngine`), plus a tiny resident `InputAgent` DEX (`5.7 KB`) for near-instant ADB key injection.

## UI Screenshots

| Deck | Num | Media |
| :---: | :---: | :---: |
| <img src="docs/screenshots/deck.png" width="250" alt="Deck tab" /> | <img src="docs/screenshots/num.png" width="250" alt="Num tab" /> | <img src="docs/screenshots/media.png" width="250" alt="Media tab" /> |

| Devices | Apps & Shortcuts | Settings |
| :---: | :---: | :---: |
| <img src="docs/screenshots/devices.png" width="250" alt="Devices sheet" /> | <img src="docs/screenshots/apps.png" width="250" alt="Apps & Shortcuts sheet" /> | <img src="docs/screenshots/settings.png" width="250" alt="Settings sheet" /> |

> Local IP addresses are intentionally blurred in the screenshots above.

## Quick Start

1. **Install AdbDeck** on your Android phone (`minSdk 24`, Android 7.0+) on the same Wi-Fi network as your TV or Set-Top Box.
2. **Open the top device switcher → tap `Scan`** (runs mDNS + LAN port `5555` discovery together), or tap **`Add by IP & port`** to enter your TV/STB manually.
3. **Approve pairing once** using whichever method your device supports — USB debugging popup (`5555`), 6-character hex code (`6466`/`6467`), or Android 11+ Wireless Debugging 6-digit PIN + pairing port (`TLS`).

## Highlights

- **Multi-Protocol Support**: Works with Classic ADB TCP (`5555`), Android TV Remote v2 (`6466`/`6467` — works with Developer Options *off*), and Android 11+ Wireless Debugging (`ADB_TLS`).
- **Near-Instant ADB Input**: Pushes a `5.7 KB` pure-Java resident `InputAgent` DEX once per session to inject keys directly via `InputManager` (avoiding per-tap `app_process` spawn overhead; falls back gracefully to `input keyevent`).
- **Multi-Device Switching**: Keep multiple TVs and STBs saved (e.g., Jio STB + Android TV), switch instantly from the top pill, and see nearby discovery badges right on the switcher.
- **Smarter Nearby Discovery**: Combines mDNS (`_adb._tcp.`, `_adb-tls-connect._tcp.`, `_adb-tls-pairing._tcp.`, `_androidtvremote2._tcp.`) with parallel subnet probing, filters out your own phone's IP, borrows friendly `ATV_V2` names for matching ADB hosts (or shows `"ADB Device"` before first connect), and swaps in the real hardware model once probed.
- **Security First**: Enforces **TOFU SHA-256 certificate pinning** on both TLS protocols instead of blindly trusting arbitrary certificates on reconnect.
- **Modern Material 3 Expressive UI**: Non-overlapping `Deck`, `Num` (with STB Red/Green/Yellow/Blue keys), and `Media` tabs, shape-morphing D-pad OK button, hold-to-repeat rockers, Dynamic Color (with clean blue fallback), compact pinned app chips, and a quick system **Cast** shortcut (`ACTION_CAST_SETTINGS`).
- **Tiny, Zero-Bloat Core**: Pure-JVM protocol modules (`756 KB` unshrunk combined) with zero `protobuf-java`, zero BouncyCastle, zero OkHttp/Ktor, zero RxJava, and zero Firebase/analytics.

## Installation

Prebuilt signed APKs are published on [GitHub Releases](https://github.com/omwardhanM/AdbDeck/releases) with `SHA256SUMS.txt` checksums.

| Variant | File | Best For |
| :--- | :--- | :--- |
| **`arm64-v8a`** *(recommended)* | [`AdbDeck-v1.0.5-arm64-v8a.apk`](https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.5/AdbDeck-v1.0.5-arm64-v8a.apk) | Most modern Android phones & tablets |
| **`armeabi-v7a`** | [`AdbDeck-v1.0.5-armeabi-v7a.apk`](https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.5/AdbDeck-v1.0.5-armeabi-v7a.apk) | Older 32-bit Android devices |
| **`x86_64`** | [`AdbDeck-v1.0.5-x86_64.apk`](https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.5/AdbDeck-v1.0.5-x86_64.apk) | x86_64 tablets, emulators & ChromeOS |
| **`universal`** | [`AdbDeck-v1.0.5-universal.apk`](https://github.com/omwardhanM/AdbDeck/releases/download/v1.0.5/AdbDeck-v1.0.5-universal.apk) | Works on any device (includes `x86`) |

Verify downloads with `sha256sum -c SHA256SUMS.txt --ignore-missing`.

## Supported Protocols

| Protocol | Ports | Pairing Method | Best For |
| :--- | :---: | :--- | :--- |
| **Classic ADB (`ADB_TCP`)** | `5555` *(or custom)* | *"Allow USB debugging?"* popup on TV | Android-based STBs & ADB-enabled Android TV boxes |
| **Android TV Remote v2 (`ATV_V2`)** | `6466` control / `6467` pair | 6-character hex code shown on TV | Standard Android TV & Google TV (no Developer Options required) |
| **Wireless Debugging (`ADB_TLS`)** | Dynamic | 6-digit decimal PIN + pairing port | Android 11+ devices using Wireless Debugging (`SPAKE2` + `HKDF-SHA256` + `AES-128-GCM` → `A_STLS`) |

<details>
<summary>Architecture & module layout (11 modules)</summary>

| Module | Type | Purpose |
| :--- | :--- | :--- |
| `deck-core` | Pure JVM | Domain models, errors, endpoint parser, transport ports |
| `deck-tls` | Pure JVM | Zero-dependency DER encoder, X.509 self-signed certs, pinned TLS contexts |
| `deck-adb` | Pure JVM | Classic ADB TCP protocol, Shell v2, `KeyInjector`, resident `InputAgent` |
| `deck-atv-v2` | Pure JVM | Zero-dependency Android TV Remote v2 protobuf wire + pairing/control clients |
| `deck-adb-tls` | Pure JVM | Android 11+ Wireless Debugging pairing & mTLS transport |
| `deck-discovery` | Pure JVM | Parallel subnet scanner, discovery coordinator, mDNS/saved registry merger |
| `deck-registry` | Pure JVM | Schema v2 device & shortcut persistence |
| `deck-engine` | Pure JVM | UI-agnostic multi-device session engine (`AdbDeckEngine`) |
| `deck-android` | Android Lib | Android NSD discovery, network monitor, file storage, engine factory |
| `deck-cli` | JVM CLI | Standalone CLI to test all three protocols from a workstation |
| `app` | Android App | Material 3 Expressive Jetpack Compose UI (`io.github.omwardhanm.adbdeck`) |

</details>

## Troubleshooting

- **TV or STB doesn't appear under Nearby**: Make sure your phone and TV/STB are on the same Wi-Fi subnet (disable router *AP/Client Isolation* and avoid guest Wi-Fi), then tap **`Scan`**.
- **Classic ADB (`5555`) connects, then shows offline/unauthorized**: Check the TV screen for the *"Allow USB debugging?"* popup and tick *"Always allow from this computer"*.
- **ADB works for apps, keys lag on older boxes**: AdbDeck automatically pushes `InputAgent` on connect and falls back to `input keyevent` if blocked by device policy.

## Building from Source

Requirements: **Git 2.30+** *(this repository uses SHA-256 object format)*, **JDK 17**, and **Android SDK** (`compileSdk 37`, `targetSdk 36`, `minSdk 24`).

```bash
git clone https://github.com/omwardhanM/AdbDeck.git
cd AdbDeck

# Run backend & app unit tests
./gradlew :deck-core:test :deck-tls:test :deck-adb:test :deck-atv-v2:test \
  :deck-adb-tls:test :deck-discovery:test :deck-registry:test :deck-engine:test \
  :app:testDebugUnitTest

# Build debug & release APKs
./gradlew :app:assembleDebug :app:assembleRelease
```

## Contributing & Feedback

Report bugs, request device support, or submit feedback via [GitHub Issues](https://github.com/omwardhanM/AdbDeck/issues/new).

## License

Licensed under the [GNU General Public License v3.0](LICENSE).

Developer: [Omwardhan Mishra](https://omwardhan.pages.dev)
