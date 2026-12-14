# Orlo desktop branding

The desktop new-tab mark, onboarding previews and check-in cards use
`branding/orlo.png`, the same source used by the macOS app and portable desktop
packagers. The intro uses the Orlo icon in both light and dark mode. The name
shown inside the app is Orlo, and compact windows are called Little Orlo.

For visual QA, use a fresh, isolated preview profile. Check the Dock and About
panel, the onboarding intro and examples, a regular and private new tab,
Settings and the import window. Check menu labels and a dark appearance too.

The upstream Ardia credit and notices remain. Ardia as a migration source,
compatibility identifiers (CLI, settings keys, AppleScript, and profile formats),
and components shipped inside the prebuilt Chromium engine are not renamed
by this UI change.

Orlo Settings keep the version, Chromium credits, browser import, redo setup
and working plugins. General does not offer Ardia's crash-report service or
update controls, which Orlo builds do not start, and does not advertise an
Orlo setup-code generator (there is no Orlo equivalent of the upstream demo).
Settings routes and search for the hidden controls are also gated. Plugin
installations still use the shipped third-party plugin artifacts and their real
command names; placeholders that cannot be installed are not displayed.
