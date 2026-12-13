# Orlo alpha

Orlo is a personal open-source browser fork based on [Ardia](https://github.com/ardia-browser/ardia), not an official Ardia release. These native Android (arm64-v8a) and macOS (Apple Silicon) builds are previews, not store releases. The sync backend is not part of this preview.

The APK is debug-signed; the Mac app uses an ad-hoc signature and is not notarized. Neither replaces an upstream Ardia installation. Use a fresh test profile and leave real sync data disconnected.

Each workflow artifact includes SHA-256 checksums, upstream license notices, and a link to the application source commit. The desktop preview retains Ardia's matching Chromium engine. The [engine build guide](https://github.com/ardia-browser/ardia/blob/main/spec/engine/build.md), pinned engine key and [upstream engine releases](https://github.com/ardia-browser/ardia/releases) identify the corresponding Chromium and Helium sources. Ardia's licensing and third-party notices remain in LICENSE, LICENSE.Apache-2.0 and NOTICE.
