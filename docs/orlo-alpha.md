# Volta alpha

Volta is a personal open-source browser fork based on [Ardia](https://github.com/ardia-browser/ardia), not an official Ardia release. These native Android (arm64-v8a) and macOS (Apple Silicon) builds are previews, not store releases. The sync backend is not part of this preview.

The APK is debug-signed; the Mac app uses an ad-hoc signature and is not notarized. Neither replaces an upstream Ardia installation. Use a fresh test profile and leave real sync data disconnected.

Each workflow artifact includes SHA-256 checksums, upstream license notices, and a link to the application source commit. The desktop preview retains Ardia's matching Chromium engine. The [engine build guide](https://github.com/ardia-browser/ardia/blob/main/spec/engine/build.md), pinned engine key and [upstream engine releases](https://github.com/ardia-browser/ardia/releases) identify the corresponding Chromium and Helium sources. Ardia's licensing and third-party notices remain in LICENSE, LICENSE.Apache-2.0 and NOTICE.

## Build and repository boundaries

| Area | Role in Volta alpha |
| --- | --- |
| `crates/ardia-app` and `crates/ardia-ui` | Native Rust desktop shell and UI. The release wrapper sets the Volta bundle identity and artwork, and strips upstream Sparkle and feedback configuration. |
| `apps/android` | Native Compose Android preview. The normal build uses Volta's application ID. Do not pass the upstream `ardiaUpgradeTarget` option for an Volta APK. |
| `apps/iphone` | Native SwiftUI target to evaluate next. Its Xcode project and ArdiaRuntime package depend on `packages/mobile-core`. Not an Volta artifact yet. |
| `apps/phone` and `packages/phone` | Legacy Expo tree and shared phone code. Native Android still imports Compose design sources, theme seeds, shortcuts, engine glue and selected Kotlin sources. Keep these trees until that dependency is removed and both mobile targets are checked. |
| `packages/mobile-core` and `crates/ardia-mobile*` | Shared Rust mobile state, UniFFI build/bindings and existing mobile sync logic. |
| `crates/ardia-sync` | Existing desktop sync primitives. The future Volta transport should sit behind the encrypted desktop/mobile sync interfaces, not replace the format or send plaintext to a server. |

The only workflow carried on `alpha` is `orlo-alpha.yml`, with read-only repository permissions and temporary artifact uploads. A same-repository PR targeting `alpha` builds the proposed merge with both Android and macOS and puts the downloads in the run’s **Artifacts** section for three days. A new push cancels the superseded run for that PR. Pushes to `alpha` retain artifacts for seven days. It does not publish to stores, websites, or GitHub Releases. External fork PRs do not run the packaging jobs. The upstream definitions on the unchanged upstream-derived branches are not used by this workflow.

On macOS, the Volta bundle skips Ardia's usage telemetry, in-app report upload, and Ardia icon restoration. On the Volta Android application ID, the upstream telemetry collector and settings do not start. Upstream downloads needed to build, including the matching Chromium engine, are deliberate read-only dependencies. This is not a network audit of the engine, websites, extensions, or other optional browser features.

## Local build

- Apple Silicon with matching Xcode and the Rust toolchain from `rust-toolchain.toml`: run `bash scripts/build-orlo-macos.sh /path/to/empty/output`. It must find the matching published engine; it does not silently substitute another engine.
- Android with JDK 17, Android SDK 37.0, NDK pinned in `packages/mobile-core/android/core.properties` and the Rust target `aarch64-linux-android`: from `apps/android`, run `./gradlew -Pardia.core.abis=arm64-v8a :app:assembleDebug`. Verify with `apksigner` and run `scripts/verify-orlo-android-brand.sh` from the repository root with the path to `aapt2` and the APK. CI debug signatures and local debug signatures may differ; do not uninstall a copy with user data just to replace its signature.

## Android tabs and Saved Links

The address bar can sit above or below the page, and can fold to a compact address pill when scrolling in either position.

The tab switcher shows a two-column preview grid. Hold and drag a regular tab onto another tab to create a group, or onto an existing group to move it there. The tab options menu remains available. Dissolving a group does not close its tabs. A section is a local browsing environment. On supported Android System WebView versions, each named section uses a distinct WebView profile with its own cookies, login sessions, and site storage. Section pills sit under tab search. Drop a regular tab onto a pill to change its section without changing its group. Drop onto **All Tabs** to clear its section; that view still shows all open regular tabs. Private tabs stay outside both kinds of organization and use their own separate, temporary profile.

Moving a tab between environments reopens its URL in the destination profile; cookies and back/forward state do not move. Existing URLs and the default profile's logins are retained on upgrade, but previously saved WebView back/forward state is not imported. Named profiles start clean. Removing a section returns its tabs to the default environment without importing any site data. A device without WebView multi-profile support cannot create or browse named environments; tabs never silently open in the default profile instead. Browser history, bookmarks, Saved Links, and app settings are still shared within the app.

On a test phone, open the same test site in two named sections and the default environment. Set different cookies and local-storage values in each. Check both values in new tabs, popups and after restarting Volta. Move one tab between sections and verify it uses only the destination values. In an authenticated download, check that only the initiating environment's cookies are used.

Open Saved Links from the tab switcher or page menu. Save a regular page from its page menu, add a URL manually, or choose **Save to Volta** in Android's share sheet and confirm the draft. The local suggestions use the supplied title, URL and domain, not a network request or an LLM. They can be edited. The collection is separate from the existing bookmarks and does not save private tabs.

Sections, tab groups and Saved Links are stored only on this Android device in this preview. They are not synced to desktop and are not an end-to-end encrypted vault or an EnvAI Teams data source yet.

## Volta Sync server URL

In Volta Settings, open **Sync** (desktop: **General → Sync**) and save an HTTPS origin under **Volta Server**, for example `https://sync.example.com` or `https://sync.example.com:8443`. Do not include `/api/v1`, credentials, query parameters, or a fragment. The address preference is local and is not shared by Ardia's folder sync. Saving an empty field explicitly leaves the server unset. **Use build default** removes your override.

Set the public build-time environment variable `ORLO_SYNC_SERVER_URL` to an HTTPS origin before building the Android app or the desktop binary. A matching GitHub Actions repository variable supplies it to the Volta Android/macOS workflow. An empty value ships without a server address. The URL is included in the application, not a credential. Saving it does not initiate a request, pair a device, or start sync.


### Register the first desktop device

In Settings → General → Sync, save the HTTPS origin, then select **Register
This Device**. The server needs `ORLO_SELF_REGISTRATION=true` and the latest
migrations. This creates a new account once; retries reuse the local device
credential. No browser data is uploaded and this does not connect an existing
account or turn on legacy folder sync. Android can join this account using a one-time pairing code; the app does not upload browser data yet.

### Add an Android phone

Use a regular macOS Volta profile with a registered account. On Android,
save the same HTTPS origin under Settings → Sync. Select **Add Phone** on Mac
and **Scan Your Mac’s Code** on Android. Compare the eight digits shown on both
devices, then confirm on both. The code expires after five minutes. Don't copy,
photograph, or show the QR code on a shared screen. A successful pairing only
registers the phone and transfers the encrypted vault key. It does not yet
synchronize browser data.

The phone and Mac use Noise NNpsk0 with ephemeral X25519 keys and a one-time
QR secret. The handshake binds the server origin, pairing ID, version and
roles. The relay sees routing information and ciphertext, never the QR
secret or the vault key. Both clients retain their device secrets in OS
protected storage. Android keeps a sealed pending credential before claiming
the device, so a connection interruption can be retried without creating
another account. The separate legacy folder sync stays unchanged.

## Interface language

On desktop, use **Settings → General → Language** to choose Italian or French.
**System default** follows the supported system language; English is the
fallback for strings without a translation. Changing this setting does not
translate websites, tab names, or other user content.

Android follows the device language by default. Android 13 and later also
offer Volta in the system’s **App languages** settings. The native iPhone
source includes Italian and French localizations through iOS settings; it
remains a separate target to build and validate in Xcode.
