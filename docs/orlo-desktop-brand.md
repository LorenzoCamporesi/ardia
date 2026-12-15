# Volta desktop branding

The desktop new-tab mark, onboarding previews and check-in cards use
`branding/orlo.png`, the same source used by the macOS app and portable desktop
packagers. The intro uses the Volta icon in both light and dark mode. The name
shown inside the app is Volta, and compact windows are called Little Volta.

For visual QA, use a fresh, isolated preview profile. Check the Dock and About
panel, the onboarding intro and examples, a regular and private new tab,
Settings and the import window. Check menu labels and a dark appearance too.

The wordmark with the Volta name is in `branding/volta-wordmark.png`.
The rebrand keeps existing application IDs, sync configuration and profile paths
so upgrades use the same local data.

The upstream Ardia credit and notices remain. Ardia as a migration source,
compatibility identifiers (CLI, settings keys, AppleScript, and profile formats),
and most components inside Chromium are not renamed by this UI change.
The Chrome Web Store install and remove buttons are an exception: their Volta
labels are built into the Chromium engine. On macOS with a prepared Chromium
tree (see [engine build setup](../spec/engine/build.md)), run:

```sh
scripts/agent/engine-build && VOLTA_LOCAL_ENGINE=1 bash scripts/build-orlo-macos.sh target/volta-store
```

Open `target/volta-store/Volta.app` and check both the install and remove labels
on an extension's Chrome Web Store page. A prebuilt engine from before this
change will still display Ardia.

Volta Settings keep the version, Chromium credits, browser import, redo setup
and working plugins. General does not offer Ardia's crash-report service or
update controls, which Volta builds do not start, and does not advertise an
Volta setup-code generator (there is no Volta equivalent of the upstream demo).
Settings routes and search for the hidden controls are also gated. Plugin
installations still use the shipped third-party plugin artifacts and their real
command names; placeholders that cannot be installed are not displayed.
